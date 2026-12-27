package com.github.tejaslamba2006.adminwatchdog.fabric;

import com.github.tejaslamba2006.adminwatchdog.fabric.mixin.CommandSourceStackAccessor;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.AuditLogStorage;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.ConfigManager;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.DiscordManager;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.MinecraftApiHelper;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.rcon.RconConsoleSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Port of the Paper CommandListener. The mixins call the static {@code on*} hooks, which
 * forward to the live instance and never let an exception escape into the game.
 *
 * Fabric deviations from Paper:
 * - Permission nodes ("adminwatchdog.bypass.*", monitored permissions) go through the Fabric
 *   permission API (LuckPerms etc. answer it); with no provider bypass nodes default to false.
 *   Monitored entries that are not valid identifiers (e.g. "minecraft.command.*") never match.
 * - "by-plugin" / %plugin% resolve to the mod namespace of an explicit "modid:command" label only;
 *   Brigadier does not record which mod registered a plain command.
 * - Only the server console and RCON count as "console"; command blocks, functions etc. are ignored.
 */
public final class CommandMonitor {

    private static final String TIME_PLACEHOLDER = ConfigManager.TIME_PLACEHOLDER;
    private static final String PLAYER_PLACEHOLDER = ConfigManager.PLAYER_PLACEHOLDER;
    private static final String COMMAND_PLACEHOLDER = ConfigManager.COMMAND_PLACEHOLDER;
    private static final String SENDER_PLACEHOLDER = ConfigManager.SENDER_PLACEHOLDER;
    private static final String PLUGIN_PLACEHOLDER = "%plugin%";
    private static final String NAMESPACE = "adminwatchdog";

    private final MinecraftServer server;
    private final ConfigManager config;
    private final DiscordManager discord;
    private final AuditLogStorage audit;
    private final Logger log;

    private final Map<UUID, DroppedItemInfo> trackedCreativeDrops = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> customResponseTriggerTimes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "AdminWatchdog-Cleanup");
        t.setDaemon(true);
        return t;
    });

    public CommandMonitor(MinecraftServer server, ConfigManager config, DiscordManager discord,
            AuditLogStorage audit, Logger log) {
        this.server = server;
        this.config = config;
        this.discord = discord;
        this.audit = audit;
        this.log = log;
        cleanup.scheduleAtFixedRate(this::cleanupExpired, 60, 60, TimeUnit.SECONDS);
    }

    public void shutdown() {
        cleanup.shutdownNow();
    }

    // ---- static hooks called by mixins ----

    public static void onPerformCommand(CommandSourceStack source, String commandString) {
        CommandMonitor m = AdminWatchdogMod.getCommandMonitor();
        if (m == null) {
            return;
        }
        try {
            m.handleCommand(source, commandString);
        } catch (Throwable t) {
            m.log.error("AdminWatchdog failed to process a command", t);
        }
    }

    public static void onGameModeChange(ServerPlayer player, GameType newMode) {
        CommandMonitor m = AdminWatchdogMod.getCommandMonitor();
        if (m == null) {
            return;
        }
        try {
            m.handleGameModeChange(player, newMode);
        } catch (Throwable t) {
            m.log.error("AdminWatchdog failed to process a gamemode change", t);
        }
    }

    public static void onCreativeSlot(ServerPlayer player, int slot, ItemStack stack) {
        CommandMonitor m = AdminWatchdogMod.getCommandMonitor();
        if (m == null) {
            return;
        }
        try {
            m.handleCreativeSlot(player, slot, stack);
        } catch (Throwable t) {
            m.log.error("AdminWatchdog failed to process a creative inventory action", t);
        }
    }

    public static void onItemDropped(ServerPlayer player, ItemEntity dropped) {
        CommandMonitor m = AdminWatchdogMod.getCommandMonitor();
        if (m == null) {
            return;
        }
        try {
            m.handleItemDropped(player, dropped);
        } catch (Throwable t) {
            m.log.error("AdminWatchdog failed to process an item drop", t);
        }
    }

    public static void onItemPickedUp(ServerPlayer picker, ItemEntity item) {
        CommandMonitor m = AdminWatchdogMod.getCommandMonitor();
        if (m == null) {
            return;
        }
        try {
            m.handleItemPickedUp(picker, item);
        } catch (Throwable t) {
            m.log.error("AdminWatchdog failed to process an item pickup", t);
        }
    }

    // ---- permission helpers ----

    private boolean isOp(ServerPlayer player) {
        return server.getPlayerList().isOp(player.nameAndId());
    }

    /** "a.b.c" maps to identifier a:b.c; anything that is not a valid identifier never matches. */
    private static boolean hasPermission(ServerPlayer player, String node) {
        int dot = node.indexOf('.');
        if (dot <= 0) {
            return false;
        }
        Identifier id = Identifier.tryBuild(node.substring(0, dot), node.substring(dot + 1));
        if (id == null) {
            return false;
        }
        // adminwatchdog.monitor is "default: op" in plugin.yml; every other node defaults to false
        if (node.equals("adminwatchdog.monitor")) {
            return player.checkPermission(id, PermissionLevel.MODERATORS);
        }
        return player.checkPermission(id, false);
    }

    private static boolean hasBypass(ServerPlayer player, String name) {
        return player.checkPermission(Identifier.fromNamespaceAndPath(NAMESPACE, "bypass." + name), false);
    }

    private boolean hasMonitoredPermission(ServerPlayer player) {
        List<String> monitoredPerms = config.getMonitoredPermissions();
        return monitoredPerms.stream().anyMatch(perm -> hasPermission(player, perm));
    }

    // ---- periodic cleanup ----

    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        long expiryTime = TimeUnit.SECONDS.toMillis(config.getCreativeItemDropTrackingDuration());
        trackedCreativeDrops.entrySet().removeIf(entry -> (now - entry.getValue().dropTime()) > expiryTime);

        long windowMillis = TimeUnit.SECONDS.toMillis(config.getCustomResponseRateLimitWindowSeconds());
        customResponseTriggerTimes.entrySet().removeIf(entry -> {
            Deque<Long> timestamps = entry.getValue();
            synchronized (timestamps) {
                while (!timestamps.isEmpty() && now - timestamps.peekFirst() > windowMillis) {
                    timestamps.pollFirst();
                }
                return timestamps.isEmpty();
            }
        });
    }

    // ---- gamemode ----

    private void handleGameModeChange(ServerPlayer player, GameType newMode) {
        if (!config.isGamemodeMonitoringEnabled()) {
            return;
        }

        GameType oldMode = player.gameMode.getGameModeForPlayer();
        if (oldMode == newMode) {
            return;
        }

        if (hasBypass(player, "gamemode")) {
            return;
        }

        boolean shouldLog = config.isOpsMonitoringEnabled() && isOp(player);
        if (!shouldLog && config.isPermissionMonitoringEnabled()) {
            shouldLog = hasMonitoredPermission(player);
        }
        if (!shouldLog) {
            return;
        }

        String playerName = player.getPlainTextName();
        String logEntry = config.getMessage("logging.gamemode-change",
                TIME_PLACEHOLDER, config.getFormattedTime(),
                PLAYER_PLACEHOLDER, playerName,
                "%oldmode%", oldMode.name(),
                "%newmode%", newMode.name());

        discord.sendGamemodeChange(playerName, oldMode.name(), newMode.name());
        writeLog(logEntry);
        audit.record("gamemode-change", playerName, logEntry);
    }

    // ---- commands ----

    private void handleCommand(CommandSourceStack source, String commandString) {
        ServerPlayer player = source.getPlayer();
        if (player != null) {
            handlePlayerCommand(player, "/" + commandString);
            return;
        }

        var raw = ((CommandSourceStackAccessor) source).adminwatchdog$getSource();
        if (raw == server) {
            handleConsoleCommand("CONSOLE", commandString);
        } else if (raw instanceof RconConsoleSource) {
            handleConsoleCommand(source.getTextName(), commandString);
        }
    }

    private void handleConsoleCommand(String senderName, String command) {
        if (!config.isConsoleMonitoringEnabled()) {
            return;
        }

        boolean customResponseTriggered = false;
        if (config.isCustomCommandResponsesEnabled()) {
            customResponseTriggered = handleCustomConsoleCommandResponse(senderName, "/" + command);
        }

        if (customResponseTriggered && config.isSuppressNormalLoggingEnabled()) {
            return;
        }

        if (config.isCommandBlacklisted("/" + command, true)) {
            return;
        }

        String logEntry = config.getMessage("logging.console-command",
                TIME_PLACEHOLDER, config.getFormattedTime(),
                SENDER_PLACEHOLDER, senderName,
                COMMAND_PLACEHOLDER, command);

        discord.sendConsoleCommand(senderName, command);
        writeLog(logEntry);
        audit.record("console-command", senderName, logEntry);
    }

    private void handlePlayerCommand(ServerPlayer player, String command) {
        boolean customResponseTriggered = false;

        if (config.isCustomCommandResponsesEnabled() && !hasBypass(player, "customresponses")
                && shouldMonitorPlayerForCustomResponses(player)) {
            customResponseTriggered = handleCustomCommandResponse(player, command);
        }

        if (customResponseTriggered && config.isSuppressNormalLoggingEnabled()) {
            return;
        }

        if (config.isCommandBlacklisted(command, false)) {
            return;
        }

        MonitoringResult result = shouldMonitorPlayer(player, command);
        if (!result.shouldLog) {
            return;
        }

        logPlayerCommand(player.getPlainTextName(), command, getOwningModName(command), result.prefix,
                result.hasSpecialPermission);
    }

    /**
     * Mod namespace of an explicit "modid:command" label (e.g. "/luckperms:lp" -> "Luckperms"),
     * or "" when the command is unqualified.
     */
    private String getOwningModName(String command) {
        String clean = command.startsWith("//") ? command.substring(2) : command.substring(command.indexOf('/') + 1);
        int space = clean.indexOf(' ');
        String label = (space == -1 ? clean : clean.substring(0, space)).toLowerCase(Locale.ROOT);

        int colon = label.indexOf(':');
        if (colon > 0) {
            return Character.toUpperCase(label.charAt(0)) + label.substring(1, colon);
        }
        return "";
    }

    private boolean shouldMonitorPlayerForCustomResponses(ServerPlayer player) {
        if (config.isAllCommandsMonitoringEnabled()) {
            return true;
        }
        if (config.isOpsMonitoringEnabled() && isOp(player)) {
            return true;
        }
        return config.isPermissionMonitoringEnabled() && hasMonitoredPermission(player);
    }

    private boolean handleCustomCommandResponse(ServerPlayer player, String command) {
        Map.Entry<String, String> match = config.findMatchingCustomResponse(command, false);
        if (match != null && !match.getValue().isEmpty()) {
            String formattedResponse = match.getValue()
                    .replace(PLAYER_PLACEHOLDER, player.getPlainTextName())
                    .replace(COMMAND_PLACEHOLDER, command)
                    .replace(TIME_PLACEHOLDER, config.getFormattedTime());

            if (config.isDiscordEnabled() && allowCustomResponseTrigger(player.getUUID().toString())) {
                discord.sendToDiscord(formattedResponse);
            }
            return true;
        }
        return false;
    }

    private boolean handleCustomConsoleCommandResponse(String senderName, String command) {
        Map.Entry<String, String> match = config.findMatchingCustomResponse(command, true);
        if (match != null && !match.getValue().isEmpty()) {
            String formattedResponse = match.getValue()
                    .replace(SENDER_PLACEHOLDER, senderName)
                    .replace(COMMAND_PLACEHOLDER, command)
                    .replace(TIME_PLACEHOLDER, config.getFormattedTime());

            if (config.isDiscordEnabled() && allowCustomResponseTrigger("console:" + senderName)) {
                discord.sendToDiscord(formattedResponse);
            }
            return true;
        }
        return false;
    }

    /** Sliding-window rate limit for custom-response Discord triggers, keyed per player or console sender. */
    private boolean allowCustomResponseTrigger(String key) {
        if (!config.isCustomResponseRateLimitEnabled()) {
            return true;
        }

        long windowMillis = TimeUnit.SECONDS.toMillis(config.getCustomResponseRateLimitWindowSeconds());
        int maxTriggers = config.getCustomResponseRateLimitMax();
        long now = System.currentTimeMillis();

        Deque<Long> timestamps = customResponseTriggerTimes.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && now - timestamps.peekFirst() > windowMillis) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxTriggers) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    private MonitoringResult shouldMonitorPlayer(ServerPlayer player, String command) {
        MonitoringResult result = new MonitoringResult();

        if (hasBypass(player, "commands")) {
            return result;
        }

        // WorldEdit-style "//" commands are always monitored
        if (config.isWorldEditMonitoringEnabled() && command.startsWith("//")) {
            result.shouldLog = true;
            result.prefix = config.getPrefix("permission");
            return result;
        }

        // Commands owned by a monitored mod are always monitored
        String modName = getOwningModName(command);
        if (!modName.isEmpty()
                && config.getMonitoredPlugins().stream().anyMatch(name -> name.equalsIgnoreCase(modName))) {
            result.shouldLog = true;
            result.prefix = config.getPrefix("permission");
            return result;
        }

        if (config.isAllCommandsMonitoringEnabled()) {
            result.shouldLog = true;
            result.prefix = config.getPrefix("normal");
            return result;
        }

        if (config.isOpsMonitoringEnabled() && isOp(player)) {
            result.shouldLog = true;
            result.prefix = config.getPrefix("op");
        }

        if (config.isPermissionMonitoringEnabled() && hasMonitoredPermission(player)) {
            result.shouldLog = true;
            result.hasSpecialPermission = true;
            result.prefix = config.getPrefix("permission");
        }

        return result;
    }

    private void logPlayerCommand(String playerName, String command, String modName, String prefix,
            boolean hasSpecialPermission) {
        String logEntry = config.getMessage("logging.player-command",
                TIME_PLACEHOLDER, config.getFormattedTime(),
                "%prefix%", prefix,
                PLAYER_PLACEHOLDER, playerName,
                COMMAND_PLACEHOLDER, command,
                PLUGIN_PLACEHOLDER, modName);

        discord.sendPlayerCommand(playerName, command, modName, hasSpecialPermission);
        writeLog(logEntry);
        audit.record("player-command", playerName, logEntry);
    }

    private static class MonitoringResult {
        boolean shouldLog = false;
        boolean hasSpecialPermission = false;
        String prefix = "";
    }

    // ---- creative inventory ----

    private void handleCreativeSlot(ServerPlayer player, int slot, ItemStack item) {
        if (!config.isCreativeInventoryMonitoringEnabled() || !player.hasInfiniteMaterials() || item.isEmpty()) {
            return;
        }
        // The client re-sends every filled slot when the creative inventory opens; only real changes count (Paper does the same).
        if (slot >= 0 && slot < player.inventoryMenu.slots.size()
                && ItemStack.matches(player.inventoryMenu.getSlot(slot).getItem(), item)) {
            return;
        }
        if (!shouldMonitorCreativeInventory(player)) {
            return;
        }

        String playerName = player.getPlainTextName();
        String itemName = MinecraftApiHelper.getItemDisplayName(item);
        String materialName = MinecraftApiHelper.materialName(item);

        String prefix;
        if (isOp(player)) {
            prefix = config.getPrefix("op");
        } else if (hasMonitoredPermission(player)) {
            prefix = config.getPrefix("permission");
        } else {
            prefix = config.getPrefix("normal");
        }

        String action = inferCreativeAction(player, slot, item);
        String messageKey = config.isCreativeInventoryDetailedLogging()
                ? "logging.creative-inventory-detailed"
                : "logging.creative-inventory";

        String logEntry = config.getMessage(messageKey,
                TIME_PLACEHOLDER, config.getFormattedTime(),
                "%prefix%", prefix,
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(item.getCount()),
                "%item%", itemName,
                "%material%", materialName,
                "%action%", action);

        discord.sendCreativeInventoryAction(playerName, item, action);
        writeLog(logEntry);
        audit.record("creative-inventory", playerName, logEntry);
    }

    private boolean shouldMonitorCreativeInventory(ServerPlayer player) {
        if (hasBypass(player, "creative")) {
            return false;
        }

        if (config.isCreativeInventoryOpsOnly()) {
            return isOp(player);
        }

        if (config.isCreativeInventoryPermissionsOnly()) {
            return config.isPermissionMonitoringEnabled() && hasMonitoredPermission(player);
        }

        if (config.isOpsMonitoringEnabled() && isOp(player)) {
            return true;
        }

        return config.isPermissionMonitoringEnabled() && hasMonitoredPermission(player);
    }

    /**
     * Best-effort action label. The creative packet only carries (slot, stack): a negative slot is a
     * drop; a stack that matches nothing already in the player's inventory menu is an item taken from
     * the creative palette; otherwise it is a rearrangement of an existing item ("place").
     */
    private String inferCreativeAction(ServerPlayer player, int slot, ItemStack item) {
        if (slot < 0) {
            return config.getMessage("creative-action.drop");
        }
        for (Slot s : player.inventoryMenu.slots) {
            if (ItemStack.isSameItemSameComponents(s.getItem(), item)) {
                return config.getMessage("creative-action.place");
            }
        }
        return config.getMessage("creative-action.take");
    }

    // ---- creative item drops ----

    private record DroppedItemInfo(String dropperName, UUID dropperUuid, ItemStack item, long dropTime) {
    }

    private void handleItemDropped(ServerPlayer player, ItemEntity droppedItem) {
        if (!config.isCreativeItemDropMonitoringEnabled() || !player.isCreative()) {
            return;
        }
        if (!shouldMonitorCreativeInventory(player)) {
            return;
        }

        ItemStack itemStack = droppedItem.getItem().copy();
        String playerName = player.getPlainTextName();

        if (config.isCreativeItemDropTrackPickup()) {
            trackedCreativeDrops.put(droppedItem.getUUID(),
                    new DroppedItemInfo(playerName, player.getUUID(), itemStack, System.currentTimeMillis()));
        }

        String logEntry = config.getMessage("logging.creative-item-drop",
                TIME_PLACEHOLDER, config.getFormattedTime(),
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(itemStack.getCount()),
                "%item%", MinecraftApiHelper.getItemDisplayName(itemStack),
                "%material%", MinecraftApiHelper.materialName(itemStack));

        discord.sendCreativeItemDrop(playerName, itemStack);
        writeLog(logEntry);
        audit.record("creative-item-drop", playerName, logEntry);
    }

    private void handleItemPickedUp(ServerPlayer picker, ItemEntity item) {
        if (!config.isCreativeItemDropMonitoringEnabled() || !config.isCreativeItemDropTrackPickup()) {
            return;
        }

        DroppedItemInfo dropInfo = trackedCreativeDrops.remove(item.getUUID());
        if (dropInfo == null || picker.getUUID().equals(dropInfo.dropperUuid())) {
            return;
        }

        String pickerName = picker.getPlainTextName();
        ItemStack stack = dropInfo.item();

        String logEntry = config.getMessage("logging.creative-item-pickup",
                TIME_PLACEHOLDER, config.getFormattedTime(),
                "%picker%", pickerName,
                "%dropper%", dropInfo.dropperName(),
                "%amount%", String.valueOf(stack.getCount()),
                "%item%", MinecraftApiHelper.getItemDisplayName(stack),
                "%material%", MinecraftApiHelper.materialName(stack));

        discord.sendCreativeItemPickup(pickerName, dropInfo.dropperName(), stack);
        writeLog(logEntry);
        audit.record("creative-item-pickup", pickerName, logEntry);
    }

    private void writeLog(String logEntry) {
        if (config.isFileLoggingEnabled()) {
            audit.writeFileLog(logEntry);
        }
    }
}
