package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Consumer;
import java.util.concurrent.TimeUnit;

public final class UpdateChecker {

    private static final String MODRINTH_PROJECT_SLUG = "adminwatchdog";
    // Filtered: the project also hosts the Paper plugin and one Fabric jar per Minecraft version.
    private static final String MODRINTH_API_URL = "https://api.modrinth.com/v2/project/%s/version?loaders=%%5B%%22fabric%%22%%5D&game_versions=%%5B%%22%s%%22%%5D";
    private static final String MODRINTH_VERSION_PAGE_URL = "https://modrinth.com/mod/%s/version/%s";
    private static final long STARTUP_DELAY_MS = 5000L;
    private static final int CONNECTION_TIMEOUT = 5000;
    private static final int READ_TIMEOUT = 10000;

    private final ConfigManager cfg;
    private final DiscordManager discord;
    private final Logger log;
    private final String currentVersion;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "AdminWatchdog-UpdateChecker");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Consumer<String> adminNotifier = message -> {
    };
    private ScheduledFuture<?> updateTask;
    private String latestVersion;
    private String downloadUrl;
    private boolean updateAvailable = false;

    public UpdateChecker(ConfigManager cfg, DiscordManager discord, String modVersion, Logger log) {
        this.cfg = cfg;
        this.discord = discord;
        this.currentVersion = modVersion;
        this.log = log;
    }

    /**
     * Receives the (MiniMessage-formatted) update notification text. The caller delivers it to
     * online admins on the server thread; it is invoked from the checker thread.
     */
    public void setAdminNotifier(Consumer<String> adminNotifier) {
        this.adminNotifier = adminNotifier;
    }

    public void startUpdateChecker() {
        if (!cfg.isUpdateCheckerEnabled()) {
            return;
        }

        updateTask = executor.schedule(this::checkForUpdates, STARTUP_DELAY_MS, TimeUnit.MILLISECONDS);

        log.info("Update checker started. Will check on startup only.");
    }

    /**
     * Stop the update checker task
     */
    public void stopUpdateChecker() {
        if (updateTask != null) {
            updateTask.cancel(false);
            updateTask = null;
        }
        executor.shutdown();
    }

    /**
     * Check for updates manually (for command use)
     */
    public CompletableFuture<UpdateResult> checkForUpdatesSync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return performUpdateCheck();
            } catch (Exception e) {
                log.warn("Failed to check for updates: {}", e.getMessage(), e);
                return new UpdateResult(false, currentVersion, currentVersion, null,
                        "Failed to check: " + e.getMessage());
            }
        });
    }

    /**
     * Async update check
     */
    private void checkForUpdates() {
        try {
            UpdateResult result = performUpdateCheck();

            if (result.isUpdateAvailable()) {
                this.updateAvailable = true;
                this.latestVersion = result.getLatestVersion();
                this.downloadUrl = result.getDownloadUrl();

                log.info("===================================");
                log.info("UPDATE AVAILABLE!");
                log.info("Current: " + currentVersion);
                log.info("Latest: " + latestVersion);
                log.info("Download: " + downloadUrl);
                log.info("===================================");

                notifyAdministrators();

                if (cfg.isUpdateNotificationDiscordEnabled()) {
                    sendDiscordUpdateNotification();
                }
            } else if (cfg.isDebugEnabled()) {
                log.info("No updates available. Current version " + currentVersion + " is up to date.");
            }

        } catch (Exception e) {
            if (cfg.isDebugEnabled()) {
                log.warn("Failed to check for updates: {}", e.getMessage(), e);
            }
        }
    }

    private UpdateResult performUpdateCheck() throws IOException {
        String projectSlug = MODRINTH_PROJECT_SLUG;
        String minecraftVersion = currentVersion.substring(currentVersion.indexOf("+mc") + 3);
        String apiUrl = String.format(MODRINTH_API_URL, projectSlug, minecraftVersion);

        URL url = URI.create(apiUrl).toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "AdminWatchdog-UpdateChecker/1.0");
        connection.setConnectTimeout(CONNECTION_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);

        int responseCode = connection.getResponseCode();
        if (responseCode != 200) {
            throw new IOException("Modrinth API returned response code: " + responseCode);
        }

        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        }

        JsonArray versions = JsonParser.parseString(response.toString()).getAsJsonArray();
        JsonObject latestVersionEntry = findLatestReleaseVersion(versions);

        String fetchedLatestVersion = latestVersionEntry.get("version_number").getAsString();
        String latestVersionId = latestVersionEntry.get("id").getAsString();

        boolean isNewer = isNewerVersion(currentVersion, fetchedLatestVersion);
        String versionPageUrl = String.format(MODRINTH_VERSION_PAGE_URL, projectSlug, latestVersionId);

        return new UpdateResult(isNewer, currentVersion, fetchedLatestVersion, versionPageUrl, null);
    }

    private JsonObject findLatestReleaseVersion(JsonArray versions) throws IOException {
        if (versions == null || versions.isEmpty()) {
            throw new IOException("Modrinth API returned no versions");
        }

        JsonObject fallback = null;
        for (JsonElement element : versions) {
            if (!element.isJsonObject()) {
                continue;
            }

            JsonObject version = element.getAsJsonObject();
            if (fallback == null) {
                fallback = version;
            }

            if (version.has("version_type")
                    && "release".equalsIgnoreCase(version.get("version_type").getAsString())) {
                return version;
            }
        }

        if (fallback != null) {
            return fallback;
        }

        throw new IOException("Modrinth API returned no valid version objects");
    }

    /**
     * Compare versions to see if latest is newer
     */
    private boolean isNewerVersion(String current, String latest) {
        try {
            String[] currentParts = current.split("\\+")[0].split("\\.");
            String[] latestParts = latest.split("\\+")[0].split("\\.");

            int maxLength = Math.max(currentParts.length, latestParts.length);

            for (int i = 0; i < maxLength; i++) {
                int currentPart = i < currentParts.length ? Integer.parseInt(currentParts[i]) : 0;
                int latestPart = i < latestParts.length ? Integer.parseInt(latestParts[i]) : 0;

                if (latestPart > currentPart) {
                    return true;
                } else if (latestPart < currentPart) {
                    return false;
                }
            }

            return false;
        } catch (NumberFormatException e) {
            return !current.equals(latest);
        }
    }

    /**
     * Notify online admins about the update
     */
    private void notifyAdministrators() {
        if (!isUpdateAvailable())
            return;

        String message = cfg.getMessage("update.notification",
                "%current%", currentVersion,
                "%latest%", latestVersion,
                "%download%", downloadUrl);

        adminNotifier.accept(message);
    }

    /**
     * Send Discord update notification
     */
    private void sendDiscordUpdateNotification() {
        if (!cfg.isDiscordEnabled()) {
            return;
        }

        String message = cfg.getMessage("discord.update-available",
                "%current%", currentVersion,
                "%latest%", latestVersion,
                "%download%", downloadUrl);

        discord.sendToDiscord(message);
    }

    /**
     * Get update status (internal state; used only within this class)
     */
    private boolean isUpdateAvailable() {
        return updateAvailable;
    }

    /**
     * Update check result
     */
    public static class UpdateResult {
        private final boolean updateAvailable;
        private final String currentVersion;
        private final String latestVersion;
        private final String downloadUrl;
        private final String error;

        public UpdateResult(boolean updateAvailable, String currentVersion, String latestVersion, String downloadUrl,
                String error) {
            this.updateAvailable = updateAvailable;
            this.currentVersion = currentVersion;
            this.latestVersion = latestVersion;
            this.downloadUrl = downloadUrl;
            this.error = error;
        }

        public boolean isUpdateAvailable() {
            return updateAvailable;
        }

        public String getCurrentVersion() {
            return currentVersion;
        }

        public String getLatestVersion() {
            return latestVersion;
        }

        public String getDownloadUrl() {
            return downloadUrl;
        }

        public String getError() {
            return error;
        }

        public boolean hasError() {
            return error != null;
        }
    }
}