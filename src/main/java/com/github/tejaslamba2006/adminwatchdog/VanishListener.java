package com.github.tejaslamba2006.adminwatchdog;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * Logs vanish state changes with the actual on/off state (not just "used /vanish").
 * Two nested listeners so each event class only loads when its integration is
 * registered — a server without SuperVanish never touches de.myzelyam classes,
 * and vice versa for net.ess3. Registered conditionally from AdminWatchdog.onEnable.
 */
public final class VanishListener {

    private final AdminWatchdog plugin;
    private final File logFile;

    public VanishListener(AdminWatchdog plugin) {
        this.plugin = plugin;
        this.logFile = new File(plugin.getDataFolder(), "commands.log");
    }

    private void logVanishChange(String playerName, boolean vanishing, String cause, String providerName) {
        if (!plugin.getConfigManager().isVanishMonitoringEnabled()) {
            return;
        }

        String state = vanishing ? plugin.getConfigManager().getMessage("vanish.state-hidden")
                : plugin.getConfigManager().getMessage("vanish.state-visible");
        String time = plugin.getConfigManager().getFormattedTime();
        String logEntry = plugin.getConfigManager().getMessage("logging.vanish-change",
                ConfigManager.PLAYER_PLACEHOLDER, playerName,
                "%state%", state,
                "%cause%", cause == null ? "" : cause,
                "%plugin%", providerName,
                ConfigManager.TIME_PLACEHOLDER, time);

        plugin.getDiscordManager().sendVanishChange(playerName, state, cause, providerName);

        if (plugin.getConfigManager().isFileLoggingEnabled()) {
            writeToLogFile(logEntry);
        }
        plugin.getAuditLogStorage().record("vanish-change", playerName, logEntry);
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

    /** Handles SuperVanish / PremiumVanish (both fire the same API event). */
    public static class SuperVanishHandler implements Listener {

        private final VanishListener parent;

        public SuperVanishHandler(VanishListener parent) {
            this.parent = parent;
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onVanishStateChange(de.myzelyam.api.vanish.PlayerVanishStateChangeEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String cause = event.getCause();
            parent.logVanishChange(event.getName(), event.isVanishing(),
                    "CONSOLE".equals(cause) ? "console" : cause,
                    "SuperVanish");
        }
    }

    /** Handles EssentialsX (net.ess3.api.events.VanishStatusChangeEvent). */
    public static class EssentialsHandler implements Listener {

        private final VanishListener parent;

        public EssentialsHandler(VanishListener parent) {
            this.parent = parent;
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onVanishStatusChange(net.ess3.api.events.VanishStatusChangeEvent event) {
            if (event.isCancelled()) {
                return;
            }
            // Note: Essentials #2604 — getAffected()/getController() are swapped;
            // getController() returns the player whose vanish status changed.
            parent.logVanishChange(event.getController().getName(), event.getValue(),
                    event.getAffected() == null ? "console" : event.getAffected().getName(),
                    "Essentials");
        }
    }
}
