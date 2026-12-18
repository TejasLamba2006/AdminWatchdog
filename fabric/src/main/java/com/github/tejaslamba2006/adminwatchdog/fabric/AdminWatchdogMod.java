package com.github.tejaslamba2006.adminwatchdog.fabric;

import com.github.tejaslamba2006.adminwatchdog.fabric.service.AuditLogStorage;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.ConfigManager;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.DiscordManager;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.UpdateChecker;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AdminWatchdogMod implements DedicatedServerModInitializer {

    public static final String MOD_ID = "adminwatchdog";
    public static final Logger LOGGER = LoggerFactory.getLogger("AdminWatchdog");

    private static AdminWatchdogMod instance;

    private MinecraftServer server;
    private volatile CommandDispatcher<CommandSourceStack> commandDispatcher;
    private ConfigManager configManager;
    private DiscordManager discordManager;
    private UpdateChecker updateChecker;
    private AuditLogStorage auditLogStorage;
    private CommandMonitor commandMonitor;

    @Override
    public void onInitializeServer() {
        instance = this;
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> {
                    commandDispatcher = dispatcher;
                    AdminCommand.register(dispatcher);
                });
        ServerLifecycleEvents.SERVER_STARTING.register(this::enable);
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            if (updateChecker != null) {
                updateChecker.startUpdateChecker();
            }
            // Force-loads every mixin target so a Minecraft update that moved a hook fails here, not on first join.
            if (Boolean.getBoolean("adminwatchdog.mixinAudit")) {
                org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
                LOGGER.info("Mixin audit passed");
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> disable());
    }

    private void enable(MinecraftServer server) {
        try {
            this.server = server;
            var configDir = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
            // "1.5.0+mc26.3" -> "1.5.0": the update checker compares against Modrinth plugin versions
            String version = FabricLoader.getInstance().getModContainer(MOD_ID)
                    .map(c -> c.getMetadata().getVersion().getFriendlyString().split("\\+")[0])
                    .orElse("unknown");

            configManager = new ConfigManager(configDir, LOGGER, version, this::canonicalCommandName);
            discordManager = new DiscordManager(configManager, LOGGER);
            updateChecker = new UpdateChecker(configManager, discordManager, version, LOGGER);
            auditLogStorage = new AuditLogStorage(configDir, configManager, LOGGER);
            commandMonitor = new CommandMonitor(server, configManager, discordManager, auditLogStorage, LOGGER);

            updateChecker.setAdminNotifier(this::notifyAdmins);

            LOGGER.info(configManager.getMessage("plugin.enabled"));
        } catch (Exception e) {
            LOGGER.error("Failed to enable AdminWatchdog", e);
            disable();
        }
    }

    private void disable() {
        try {
            if (updateChecker != null) {
                updateChecker.stopUpdateChecker();
            }
            if (commandMonitor != null) {
                commandMonitor.shutdown();
            }
            if (discordManager != null) {
                discordManager.shutdown();
            }
            if (auditLogStorage != null) {
                auditLogStorage.shutdown();
            }
            if (configManager != null) {
                LOGGER.info(configManager.getMessage("plugin.disabled"));
            }
        } catch (Exception e) {
            LOGGER.warn("Error during AdminWatchdog shutdown: {}", e.getMessage());
        } finally {
            commandMonitor = null;
            updateChecker = null;
            discordManager = null;
            auditLogStorage = null;
            configManager = null;
            server = null;
        }
    }

    /** Canonical registered name of a command label (aliases are redirect nodes), or null if unknown. */
    private String canonicalCommandName(String label) {
        CommandDispatcher<CommandSourceStack> d = commandDispatcher;
        if (d == null) {
            return null;
        }
        CommandNode<CommandSourceStack> node = d.getRoot().getChild(label);
        if (node == null) {
            return null;
        }
        return node.getRedirect() != null ? node.getRedirect().getName() : node.getName();
    }

    private void notifyAdmins(String message) {
        MinecraftServer s = server;
        if (s == null) {
            return;
        }
        s.execute(() -> {
            var component = configManager.deserializeConfiguredMessage(message);
            var node = Identifier.fromNamespaceAndPath(MOD_ID, "update.notify");
            for (ServerPlayer player : s.getPlayerList().getPlayers()) {
                if (player.checkPermission(node, PermissionLevel.MODERATORS)) {
                    player.sendSystemMessage(component);
                }
            }
        });
    }

    public static AdminWatchdogMod getInstance() {
        return instance;
    }

    public static CommandMonitor getCommandMonitor() {
        AdminWatchdogMod m = instance;
        return m == null ? null : m.commandMonitor;
    }

    public MinecraftServer getServer() {
        return server;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public DiscordManager getDiscordManager() {
        return discordManager;
    }

    public UpdateChecker getUpdateChecker() {
        return updateChecker;
    }

    public AuditLogStorage getAuditLogStorage() {
        return auditLogStorage;
    }
}
