package com.github.tejaslamba2006.adminwatchdog;

import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;
import org.bukkit.plugin.java.JavaPlugin;

public final class AdminWatchdog extends JavaPlugin {

    private static final String COMMAND_NAME = "adminwatchdog";
    private static final int BSTATS_PLUGIN_ID = 29010;

    private static AdminWatchdog instance;
    private DiscordManager discordManager;
    private ConfigManager configManager;
    private UpdateChecker updateChecker;
    private AuditLogStorage auditLogStorage;
    private Metrics metrics;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            saveResource("messages.yml", false);

            instance = this;
            configManager = new ConfigManager(this);
            discordManager = new DiscordManager(this);
            updateChecker = new UpdateChecker(this);
            auditLogStorage = new AuditLogStorage(this);

            getServer().getPluginManager().registerEvents(new CommandListener(this), this);
            registerVanishListener();

            Commands commandHandler = new Commands(this);
            if (this.getCommand(COMMAND_NAME) != null) {
                this.getCommand(COMMAND_NAME).setExecutor(commandHandler);
                this.getCommand(COMMAND_NAME).setTabCompleter(commandHandler);
            } else {
                getLogger().warning("Command '" + COMMAND_NAME + "' not found in plugin.yml!");
            }

            if (updateChecker != null) {
                updateChecker.startUpdateChecker();
            }

            // Initialize bStats metrics
            initializeMetrics();

            if (configManager != null) {
                getLogger().info(configManager.getMessage("plugin.enabled"));
            }
        } catch (Exception e) {
            getLogger().severe("Failed to enable plugin: " + e.getMessage());
            e.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    /**
     * Registers vanish integrations only when the providing plugin is installed.
     * Class-level checks (Class.forName) prevent NoClassDefFoundError on servers
     * without SuperVanish/Essentials — the nested handler classes only load when
     * their plugin is present.
     */
    private void registerVanishListener() {
        org.bukkit.plugin.Plugin superVanish = getServer().getPluginManager().getPlugin("SuperVanish");
        boolean premiumVanish = getServer().getPluginManager().getPlugin("PremiumVanish") != null;
        if (superVanish != null || premiumVanish) {
            try {
                Class.forName("de.myzelyam.api.vanish.PlayerVanishStateChangeEvent");
                getServer().getPluginManager()
                        .registerEvents(new VanishListener.SuperVanishHandler(new VanishListener(this)), this);
                getLogger().info("SuperVanish/PremiumVanish detected - vanish logging enabled.");
            } catch (ClassNotFoundException e) {
                getLogger().warning(
                        "SuperVanish/PremiumVanish found but its API is unavailable; vanish logging for it is disabled.");
            }
        }

        if (getServer().getPluginManager().getPlugin("Essentials") != null) {
            try {
                Class.forName("net.ess3.api.events.VanishStatusChangeEvent");
                getServer().getPluginManager()
                        .registerEvents(new VanishListener.EssentialsHandler(new VanishListener(this)), this);
                getLogger().info("Essentials detected - vanish logging enabled.");
            } catch (ClassNotFoundException e) {
                getLogger().warning(
                        "Essentials found but its API is unavailable; vanish logging for it is disabled.");
            }
        }
    }

    private void initializeMetrics() {
        metrics = new Metrics(this, BSTATS_PLUGIN_ID);

        metrics.addCustomChart(
                new SimplePie("discord_enabled", () -> configManager.isDiscordEnabled() ? "Enabled" : "Disabled"));

        metrics.addCustomChart(new SimplePie("creative_monitoring",
                () -> configManager.isCreativeInventoryMonitoringEnabled() ? "Enabled" : "Disabled"));

        metrics.addCustomChart(new SimplePie("custom_responses",
                () -> configManager.isCustomCommandResponsesEnabled() ? "Enabled" : "Disabled"));

        metrics.addCustomChart(new SimplePie("item_drop_tracking",
                () -> configManager.isCreativeItemDropMonitoringEnabled() ? "Enabled" : "Disabled"));
    }

    @Override
    public void onDisable() {
        try {
            if (updateChecker != null) {
                updateChecker.stopUpdateChecker();
            }
            if (discordManager != null) {
                discordManager.shutdown();
            }
            if (auditLogStorage != null) {
                auditLogStorage.shutdown();
            }
            if (configManager != null) {
                getLogger().info(configManager.getMessage("plugin.disabled"));
            }
        } catch (Exception e) {
            getLogger().warning("Error during plugin shutdown: " + e.getMessage());
        } finally {
            instance = null;
        }
    }

    public static AdminWatchdog getInstance() {
        return instance;
    }

    public DiscordManager getDiscordManager() {
        return discordManager;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public UpdateChecker getUpdateChecker() {
        return updateChecker;
    }

    public AuditLogStorage getAuditLogStorage() {
        return auditLogStorage;
    }
}