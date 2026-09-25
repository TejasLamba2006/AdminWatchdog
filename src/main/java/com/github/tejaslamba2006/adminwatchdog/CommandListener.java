package com.github.tejaslamba2006.adminwatchdog;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class CommandListener implements Listener {

    private static final String TIME_PLACEHOLDER = ConfigManager.TIME_PLACEHOLDER;
    private static final String PLAYER_PLACEHOLDER = ConfigManager.PLAYER_PLACEHOLDER;
    private static final String COMMAND_PLACEHOLDER = ConfigManager.COMMAND_PLACEHOLDER;
    private static final String PLUGIN_PLACEHOLDER = "%plugin%";

    private final File logFile;
    private final AdminWatchdog plugin;

    private final Map<UUID, DroppedItemInfo> trackedCreativeDrops = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> customResponseTriggerTimes = new ConcurrentHashMap<>();

    public CommandListener(AdminWatchdog plugin) {
        this.plugin = plugin;
        File dataFolder = plugin.getDataFolder();
        if (!dataFolder.exists()) {
            dataFolder.mkdirs();
        }

        logFile = new File(dataFolder, "commands.log");
        try {
            if (!logFile.exists()) {
                boolean created = logFile.createNewFile();
                if (!created) {
                    plugin.getLogger().warning(plugin.getConfigManager().getMessage("errors.log-file-creation-failed"));
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        startDropCleanupTask();
    }

    private void startDropCleanupTask() {
        // ponytail: legacy Bukkit scheduler replaced with Folia async scheduler;
        // 20L * 60 ticks = 60_000 ms, matching the prior interval
        plugin.getServer().getAsyncScheduler().runAtFixedRate(
                plugin,
                task -> {
                    long now = System.currentTimeMillis();
                    int trackingDuration = plugin.getConfigManager().getCreativeItemDropTrackingDuration();
                    long expiryTime = TimeUnit.SECONDS.toMillis(trackingDuration);
                    trackedCreativeDrops.entrySet().removeIf(entry -> (now - entry.getValue().dropTime()) > expiryTime);
                },
                60_000L, 60_000L, TimeUnit.MILLISECONDS);
    }

    @EventHandler
    public void onGamemodeChange(PlayerGameModeChangeEvent event) {
        if (!plugin.getConfigManager().isGamemodeMonitoringEnabled()) {
            return;
        }

        Player player = event.getPlayer();

        if (player.hasPermission("adminwatchdog.bypass.gamemode")) {
            return;
        }

        String playerName = player.getName();
        GameMode newMode = event.getNewGameMode();
        GameMode oldMode = player.getGameMode();

        boolean shouldLog = plugin.getConfigManager().isOpsMonitoringEnabled() && player.isOp();

        if (plugin.getConfigManager().isPermissionMonitoringEnabled()) {
            List<String> monitoredPerms = plugin.getConfigManager().getMonitoredPermissions();
            for (String perm : monitoredPerms) {
                if (player.hasPermission(perm)) {
                    shouldLog = true;
                    break;
                }
            }
        }

        if (!shouldLog) {
            return;
        }

        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.gamemode-change",
                TIME_PLACEHOLDER, time,
                PLAYER_PLACEHOLDER, playerName,
                "%oldmode%", oldMode.name(),
                "%newmode%", newMode.name());

        plugin.getDiscordManager().sendGamemodeChange(playerName, oldMode.name(), newMode.name());

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("gamemode-change", playerName, logEntry);
    }

    @EventHandler
    public void onConsoleCommand(ServerCommandEvent event) {
        if (!plugin.getConfigManager().isConsoleMonitoringEnabled()) {
            return;
        }

        String senderName = event.getSender().getName();
        String command = event.getCommand();
        boolean customResponseTriggered = false;

        if (plugin.getConfigManager().isCustomCommandResponsesEnabled()) {
            customResponseTriggered = handleCustomConsoleCommandResponse(senderName, "/" + command);
        }

        if (customResponseTriggered && plugin.getConfigManager().isSuppressNormalLoggingEnabled()) {
            return;
        }

        if (plugin.getConfigManager().isCommandBlacklisted("/" + command, true)) {
            return;
        }

        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.console-command",
                TIME_PLACEHOLDER, time,
                "%sender%", senderName,
                COMMAND_PLACEHOLDER, command);

        plugin.getDiscordManager().sendConsoleCommand(senderName, command);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("console-command", senderName, logEntry);
    }

    @EventHandler
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        String command = event.getMessage();
        boolean customResponseTriggered = false;

        if (plugin.getConfigManager().isCustomCommandResponsesEnabled()
                && !player.hasPermission("adminwatchdog.bypass.customresponses")) {

            if (shouldMonitorPlayerForCustomResponses(player)) {
                customResponseTriggered = handleCustomCommandResponse(player, command);
            }
        }

        if (customResponseTriggered && plugin.getConfigManager().isSuppressNormalLoggingEnabled()) {
            return;
        }

        if (plugin.getConfigManager().isCommandBlacklisted(command, false)) {
            return;
        }

        MonitoringResult result = shouldMonitorPlayer(player, command);
        if (!result.shouldLog) {
            return;
        }

        logPlayerCommand(player.getName(), command, getOwningPluginName(command), result.prefix,
                result.hasSpecialPermission);
    }

    /**
     * Resolves the plugin that owns a command (e.g. "/lp" -> "LuckPerms") via the
     * command map, so aliases and "plugin:command" syntax resolve to the same owner.
     * WorldEdit-style commands (e.g. "//pos1") are registered with the "//" as part
     * of the name, so it is kept intact for the lookup. Returns "" when the owner
     * can't be determined.
     */
    private String getOwningPluginName(String command) {
        String clean = command.startsWith("//") ? command.substring(2) : command.substring(command.indexOf('/') + 1);
        int space = clean.indexOf(' ');
        String label = (space == -1 ? clean : clean.substring(0, space)).toLowerCase();

        int colon = label.indexOf(':');
        if (colon != -1) {
            // explicit "plugin:command" — the plugin part is the owner
            return capitalize(label.substring(0, colon));
        }

        try {
            String lookup = command.startsWith("//") ? "//" + label : label;
            org.bukkit.command.Command mapped = plugin.getServer().getCommandMap().getCommand(lookup);
            if (mapped instanceof org.bukkit.command.PluginIdentifiableCommand identifiable) {
                return identifiable.getPlugin().getName();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private boolean shouldMonitorPlayerForCustomResponses(Player player) {

        if (player.hasPermission("adminwatchdog.bypass.customresponses")) {
            return false;
        }

        if (plugin.getConfigManager().isAllCommandsMonitoringEnabled()) {
            return true;
        }

        if (plugin.getConfigManager().isOpsMonitoringEnabled() && player.isOp()) {
            return true;
        }

        if (plugin.getConfigManager().isPermissionMonitoringEnabled()) {
            return hasMonitoredPermission(player);
        }

        return false;
    }

    private boolean handleCustomCommandResponse(Player player, String command) {
        Map.Entry<String, String> match = plugin.getConfigManager().findMatchingCustomResponse(command, false);
        if (match != null && !match.getValue().isEmpty()) {
            String formattedResponse = match.getValue()
                    .replace(PLAYER_PLACEHOLDER, player.getName())
                    .replace(COMMAND_PLACEHOLDER, command)
                    .replace(TIME_PLACEHOLDER, plugin.getConfigManager().getFormattedTime());

            if (plugin.getConfigManager().isDiscordEnabled()
                    && allowCustomResponseTrigger(player.getUniqueId().toString())) {
                plugin.getDiscordManager().sendToDiscord(formattedResponse);
            }
            return true;
        }
        return false;
    }

    private boolean handleCustomConsoleCommandResponse(String senderName, String command) {
        Map.Entry<String, String> match = plugin.getConfigManager().findMatchingCustomResponse(command, true);
        if (match != null && !match.getValue().isEmpty()) {
            String formattedResponse = match.getValue()
                    .replace("%sender%", senderName)
                    .replace(COMMAND_PLACEHOLDER, command)
                    .replace(TIME_PLACEHOLDER, plugin.getConfigManager().getFormattedTime());

            if (plugin.getConfigManager().isDiscordEnabled()
                    && allowCustomResponseTrigger("console:" + senderName)) {
                plugin.getDiscordManager().sendToDiscord(formattedResponse);
            }
            return true;
        }
        return false;
    }

    /**
     * Sliding-window rate limit for custom-response Discord triggers, keyed per player
     * (or console sender). Prunes on each check rather than running a separate cleanup task.
     */
    private boolean allowCustomResponseTrigger(String key) {
        if (!plugin.getConfigManager().isCustomResponseRateLimitEnabled()) {
            return true;
        }

        long windowMillis = TimeUnit.SECONDS.toMillis(plugin.getConfigManager().getCustomResponseRateLimitWindowSeconds());
        int maxTriggers = plugin.getConfigManager().getCustomResponseRateLimitMax();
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

    private MonitoringResult shouldMonitorPlayer(Player player, String command) {
        MonitoringResult result = new MonitoringResult();

        if (player.hasPermission("adminwatchdog.bypass.commands")) {
            return result;
        }

        // WorldEdit-style "//" commands are always monitored
        if (plugin.getConfigManager().isWorldEditMonitoringEnabled() && command.startsWith("//")) {
            result.shouldLog = true;
            result.prefix = plugin.getConfigManager().getPrefix("permission");
            return result;
        }

        // Commands owned by a monitored plugin are always monitored
        String pluginName = getOwningPluginName(command);
        if (!pluginName.isEmpty() && plugin.getConfigManager().getMonitoredPlugins().stream()
                .anyMatch(name -> name.equalsIgnoreCase(pluginName))) {
            result.shouldLog = true;
            result.prefix = plugin.getConfigManager().getPrefix("permission");
            return result;
        }

        if (plugin.getConfigManager().isAllCommandsMonitoringEnabled()) {
            result.shouldLog = true;
            result.prefix = plugin.getConfigManager().getPrefix("normal");
            return result;
        }

        if (plugin.getConfigManager().isOpsMonitoringEnabled() && player.isOp()) {
            result.shouldLog = true;
            result.prefix = plugin.getConfigManager().getPrefix("op");
        }

        if (plugin.getConfigManager().isPermissionMonitoringEnabled() && hasMonitoredPermission(player)) {
            result.shouldLog = true;
            result.hasSpecialPermission = true;
            result.prefix = plugin.getConfigManager().getPrefix("permission");
        }

        return result;
    }

    private boolean hasMonitoredPermission(Player player) {
        List<String> monitoredPerms = plugin.getConfigManager().getMonitoredPermissions();
        return monitoredPerms.stream().anyMatch(player::hasPermission);
    }

    private void logPlayerCommand(String playerName, String command, String pluginName, String prefix,
            boolean hasSpecialPermission) {
        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.player-command",
                TIME_PLACEHOLDER, time,
                "%prefix%", prefix,
                PLAYER_PLACEHOLDER, playerName,
                COMMAND_PLACEHOLDER, command,
                PLUGIN_PLACEHOLDER, pluginName);

        plugin.getDiscordManager().sendPlayerCommand(playerName, command, pluginName, hasSpecialPermission);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("player-command", playerName, logEntry);
    }

    private static class MonitoringResult {
        boolean shouldLog = false;
        boolean hasSpecialPermission = false;
        String prefix = "";
    }

    @EventHandler
    public void onCreativeInventory(InventoryCreativeEvent event) {
        if (!plugin.getConfigManager().isCreativeInventoryMonitoringEnabled()) {
            return;
        }

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        ItemStack item = event.getCursor();

        if (item.getType() == Material.AIR) {
            return;
        }

        boolean shouldLog = shouldMonitorCreativeInventory(player);
        if (!shouldLog) {
            return;
        }

        logCreativeInventoryAction(player, item, event);
    }

    private boolean shouldMonitorCreativeInventory(Player player) {

        if (player.hasPermission("adminwatchdog.bypass.creative")) {
            return false;
        }

        if (plugin.getConfigManager().isCreativeInventoryOpsOnly()) {
            return player.isOp();
        }

        if (plugin.getConfigManager().isCreativeInventoryPermissionsOnly()) {
            if (!plugin.getConfigManager().isPermissionMonitoringEnabled()) {
                return false;
            }
            return hasMonitoredPermission(player);
        }

        if (plugin.getConfigManager().isOpsMonitoringEnabled() && player.isOp()) {
            return true;
        }

        if (plugin.getConfigManager().isPermissionMonitoringEnabled() && hasMonitoredPermission(player)) {
            return true;
        }

        return false;
    }

    private void logCreativeInventoryAction(Player player, ItemStack item, InventoryCreativeEvent event) {
        String playerName = player.getName();
        String itemName = getItemDisplayName(item);
        String materialName = item.getType().name();
        int amount = item.getAmount();

        String prefix;

        if (player.isOp()) {
            prefix = plugin.getConfigManager().getPrefix("op");
        } else if (hasMonitoredPermission(player)) {
            prefix = plugin.getConfigManager().getPrefix("permission");
        } else {
            prefix = plugin.getConfigManager().getPrefix("normal");
        }

        String time = plugin.getConfigManager().getFormattedTime();
        String action = inferCreativeAction(event);
        String messageKey = plugin.getConfigManager().isCreativeInventoryDetailedLogging()
                ? "logging.creative-inventory-detailed"
                : "logging.creative-inventory";

        String logEntry = plugin.getConfigManager().getMessage(messageKey,
                TIME_PLACEHOLDER, time,
                "%prefix%", prefix,
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", materialName,
                "%action%", action);

        plugin.getDiscordManager().sendCreativeInventoryAction(playerName, item, action);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("creative-inventory", playerName, logEntry);
    }

    private String getItemDisplayName(ItemStack item) {
        return MinecraftApiHelper.getItemDisplayName(item);
    }

    /**
     * Best-effort action label for a creative inventory click. Bukkit hardcodes
     * ClickType.CREATIVE + PLACE_ALL into InventoryCreativeEvent, so the real
     * action isn't exposed — but the clicked slot's type is:
     * CREATIVE tab = item picked from the creative menu, player-inventory slot =
     * item placed into inventory, OUTSIDE = item dropped. Not perfect (e.g. a
     * shift-click can blur the line), hence "best-effort".
     */
    private String inferCreativeAction(InventoryCreativeEvent event) {
        if (event.getSlotType() == org.bukkit.event.inventory.InventoryType.SlotType.OUTSIDE) {
            return plugin.getConfigManager().getMessage("creative-action.drop");
        }
        // In the CREATIVE view, slots 0-44 are the player's inventory; the creative
        // item palette lives at raw slot >= 45 (SlotType has no CREATIVE value).
        if (event.getView().getType() == org.bukkit.event.inventory.InventoryType.CREATIVE
                && event.getSlot() >= 45) {
            return plugin.getConfigManager().getMessage("creative-action.take");
        }
        return plugin.getConfigManager().getMessage("creative-action.place");
        // ponytail: slot heuristic; per-action tracking via packet listeners if ever needed
    }

    private void writeToLogFile(String logEntry) {
        CompletableFuture.runAsync(() -> {
            try (FileWriter writer = new FileWriter(logFile, true)) {
                writer.write(logEntry + System.lineSeparator());
            } catch (IOException e) {
                if (plugin.getConfigManager().isDebugEnabled()) {
                    e.printStackTrace();
                }
            }
        });
    }

    /**
     * Stores info about items dropped from creative mode
     */
    private record DroppedItemInfo(String dropperName, UUID dropperUuid, ItemStack item, long dropTime) {
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (event.isCancelled()) {
            return;
        }

        if (!plugin.getConfigManager().isCreativeItemDropMonitoringEnabled()) {
            return;
        }

        Player player = event.getPlayer();

        if (player.getGameMode() != GameMode.CREATIVE) {
            return;
        }

        if (player.hasPermission("adminwatchdog.bypass.creative")) {
            return;
        }

        if (!shouldMonitorCreativeInventory(player)) {
            return;
        }

        Item droppedItem = event.getItemDrop();
        ItemStack itemStack = droppedItem.getItemStack();

        if (plugin.getConfigManager().isCreativeItemDropTrackPickup()) {
            trackedCreativeDrops.put(droppedItem.getUniqueId(),
                    new DroppedItemInfo(player.getName(), player.getUniqueId(), itemStack.clone(),
                            System.currentTimeMillis()));
        }

        logCreativeItemDrop(player, itemStack);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        if (event.isCancelled()) {
            return;
        }

        if (!plugin.getConfigManager().isCreativeItemDropMonitoringEnabled()) {
            return;
        }

        if (!plugin.getConfigManager().isCreativeItemDropTrackPickup()) {
            return;
        }

        if (!(event.getEntity() instanceof Player picker)) {
            return;
        }

        Item item = event.getItem();
        UUID itemUuid = item.getUniqueId();

        DroppedItemInfo dropInfo = trackedCreativeDrops.remove(itemUuid);
        if (dropInfo == null) {
            return;
        }

        if (picker.getUniqueId().equals(dropInfo.dropperUuid())) {
            return;
        }

        logCreativeItemPickup(picker, dropInfo);
    }

    private void logCreativeItemDrop(Player player, ItemStack item) {
        String playerName = player.getName();
        String itemName = getItemDisplayName(item);
        String materialName = item.getType().name();
        int amount = item.getAmount();

        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.creative-item-drop",
                TIME_PLACEHOLDER, time,
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", materialName);

        plugin.getDiscordManager().sendCreativeItemDrop(playerName, item);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("creative-item-drop", playerName, logEntry);
    }

    private void logCreativeItemPickup(Player picker, DroppedItemInfo dropInfo) {
        String pickerName = picker.getName();
        String dropperName = dropInfo.dropperName();
        ItemStack item = dropInfo.item();
        String itemName = getItemDisplayName(item);
        String materialName = item.getType().name();
        int amount = item.getAmount();

        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.creative-item-pickup",
                TIME_PLACEHOLDER, time,
                "%picker%", pickerName,
                "%dropper%", dropperName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", materialName);

        plugin.getDiscordManager().sendCreativeItemPickup(pickerName, dropperName, item);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("creative-item-pickup", pickerName, logEntry);
    }
}
