package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class DiscordManager {

    private static final String TIME_PLACEHOLDER = ConfigManager.TIME_PLACEHOLDER;
    private static final String PLAYER_PLACEHOLDER = ConfigManager.PLAYER_PLACEHOLDER;
    private static final String COMMAND_PLACEHOLDER = ConfigManager.COMMAND_PLACEHOLDER;
    private static final String SENDER_PLACEHOLDER = ConfigManager.SENDER_PLACEHOLDER;
    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final int MAX_LORE_LENGTH = 200;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final long ERROR_LOG_THROTTLE_MS = 30_000L;

    private final ConfigManager cfg;
    private final Logger log;
    private final ConcurrentLinkedQueue<String> batchedMessages = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean flushingBatch = new AtomicBoolean(false);
    private final AtomicBoolean missingWebhookWarned = new AtomicBoolean(false);
    private final AtomicInteger suppressedErrorCount = new AtomicInteger(0);
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "AdminWatchdog-Discord");
        thread.setDaemon(true);
        return thread;
    });
    private volatile ScheduledFuture<?> batchFlushTask;
    private volatile long rateLimitedUntilMs = 0L;
    private volatile long lastErrorLogTimeMs = 0L;

    public DiscordManager(ConfigManager cfg, Logger log) {
        this.cfg = cfg;
        this.log = log;
        startBatchingTaskIfEnabled();
    }

    private boolean isWebhookConfigured() {
        String webhookUrl = cfg.getWebhookUrl();
        if (webhookUrl == null || webhookUrl.trim().isEmpty()) {
            if (missingWebhookWarned.compareAndSet(false, true)) {
                log.warn(cfg.getMessage("errors.webhook-not-set"));
            }
            return false;
        }
        return true;
    }

    public void reload() {
        missingWebhookWarned.set(false);
        if (batchFlushTask != null) {
            batchFlushTask.cancel(false);
            batchFlushTask = null;
        }
        startBatchingTaskIfEnabled();
    }

    public void sendToDiscord(String message) {
        if (!cfg.isDiscordEnabled() || !isWebhookConfigured()) {
            return;
        }

        if (cfg.isDiscordBatchingEnabled()) {
            batchedMessages.offer(message);

            int maxBatchMessages = cfg.getDiscordBatchMaxMessages();
            if (batchedMessages.size() >= maxBatchMessages) {
                executor.execute(this::flushBatchedMessages);
            }
            return;
        }

        executor.execute(() -> {
            JsonObject payload = new JsonObject();
            payload.addProperty("content", truncate(sanitize(message)));
            JsonObject allowedMentions = new JsonObject();
            JsonArray parse = new JsonArray();
            parse.add("users");
            parse.add("roles");
            parse.add("everyone");
            allowedMentions.add("parse", parse);
            payload.add("allowed_mentions", allowedMentions);
            postToWebhook(payload.toString());
        });
    }

    private void startBatchingTaskIfEnabled() {
        if (!cfg.isDiscordBatchingEnabled()) {
            return;
        }

        long intervalMillis = cfg.getDiscordBatchIntervalMs();
        batchFlushTask = executor.scheduleAtFixedRate(this::flushBatchedMessages,
                intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    private void flushBatchedMessages() {
        if (!cfg.isDiscordBatchingEnabled()) {
            return;
        }

        if (System.currentTimeMillis() < rateLimitedUntilMs) {
            return;
        }

        if (!flushingBatch.compareAndSet(false, true)) {
            return;
        }

        try {
            String nextBatch;
            while (System.currentTimeMillis() >= rateLimitedUntilMs && (nextBatch = buildNextBatchMessage()) != null) {
                JsonObject payload = new JsonObject();
                payload.addProperty("content", truncate(sanitize(nextBatch)));
                JsonObject allowedMentions = new JsonObject();
                JsonArray parse = new JsonArray();
                parse.add("users");
                parse.add("roles");
                parse.add("everyone");
                allowedMentions.add("parse", parse);
                payload.add("allowed_mentions", allowedMentions);
                postToWebhook(payload.toString());
            }
        } finally {
            flushingBatch.set(false);
        }
    }

    private String buildNextBatchMessage() {
        String firstMessage = batchedMessages.poll();
        if (firstMessage == null) {
            return null;
        }

        int maxBatchMessages = cfg.getDiscordBatchMaxMessages();
        int maxCombinedLength = cfg.getDiscordBatchMaxCombinedLength();

        StringBuilder combined = new StringBuilder(firstMessage);
        int messagesAdded = 1;

        while (messagesAdded < maxBatchMessages) {
            String nextMessage = batchedMessages.peek();
            if (nextMessage == null) {
                break;
            }

            int nextLength = combined.length() + 1 + nextMessage.length();
            if (nextLength > maxCombinedLength) {
                break;
            }

            batchedMessages.poll();
            combined.append('\n').append(nextMessage);
            messagesAdded++;
        }

        return combined.toString();
    }

    public void shutdown() {
        if (batchFlushTask != null) {
            batchFlushTask.cancel(false);
            batchFlushTask = null;
        }

        if (!batchedMessages.isEmpty()) {
            executor.execute(this::flushBatchedMessages);
        }

        executor.shutdown();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void sendGamemodeChange(String playerName, String oldMode, String newMode) {
        String time = cfg.getFormattedTime();
        String message = cfg.getMessage("discord.gamemode-change",
                PLAYER_PLACEHOLDER, playerName,
                "%oldmode%", oldMode,
                "%newmode%", newMode,
                TIME_PLACEHOLDER, time);
        sendToDiscord(message);
    }

    public void sendConsoleCommand(String senderName, String command) {
        String time = cfg.getFormattedTime();
        String message = cfg.getMessage("discord.console-command",
                SENDER_PLACEHOLDER, senderName,
                COMMAND_PLACEHOLDER, command,
                TIME_PLACEHOLDER, time);
        sendToDiscord(message);
    }

    public void sendPlayerCommand(String playerName, String command, String pluginName, boolean hasPermission) {
        String time = cfg.getFormattedTime();
        String messageKey = hasPermission ? "discord.permission-command" : "discord.player-command";
        String message = cfg.getMessage(messageKey,
                PLAYER_PLACEHOLDER, playerName,
                COMMAND_PLACEHOLDER, command,
                "%plugin%", pluginName.isEmpty() ? "unknown" : pluginName,
                TIME_PLACEHOLDER, time);

        sendToDiscord(message);
    }

    public void sendCreativeInventoryAction(String playerName, ItemStack item, String action) {
        if (!cfg.isDiscordEnabled()) {
            return;
        }

        if (cfg.isDiscordEmbedsEnabled()
                && cfg.isCreativeInventoryEmbedsEnabled()) {
            sendEmbed(item, action + " Creative Item", null,
                    List.of(Map.entry("Player", playerName)),
                    () -> sendCreativeInventorySimple(playerName, item, action));
        } else {
            sendCreativeInventorySimple(playerName, item, action);
        }
    }

    private void sendCreativeInventorySimple(String playerName, ItemStack item, String action) {
        String time = cfg.getFormattedTime();
        String itemName = getItemDisplayName(item);
        String materialName = MinecraftApiHelper.materialName(item);
        int amount = item.getCount();

        String messageKey = cfg.isCreativeInventoryDetailedLogging()
                ? "discord.creative-inventory-detailed"
                : "discord.creative-inventory";

        String message = cfg.getMessage(messageKey,
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", materialName,
                "%action%", action,
                TIME_PLACEHOLDER, time);
        sendToDiscord(message);
    }

    public void sendCreativeItemDrop(String playerName, ItemStack item) {
        if (!cfg.isDiscordEnabled()) {
            return;
        }

        if (cfg.isDiscordEmbedsEnabled()) {
            sendEmbed(item, "📦 Creative Item Dropped", null,
                    List.of(Map.entry("Dropped By", playerName)),
                    () -> sendCreativeItemDropSimple(playerName, item));
        } else {
            sendCreativeItemDropSimple(playerName, item);
        }
    }

    private void sendCreativeItemDropSimple(String playerName, ItemStack item) {
        String time = cfg.getFormattedTime();
        String itemName = getItemDisplayName(item);
        int amount = item.getCount();

        String message = cfg.getMessage("discord.creative-item-drop",
                PLAYER_PLACEHOLDER, playerName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", MinecraftApiHelper.materialName(item),
                TIME_PLACEHOLDER, time);
        sendToDiscord(message);
    }

    public void sendCreativeItemPickup(String pickerName, String dropperName, ItemStack item) {
        if (!cfg.isDiscordEnabled()) {
            return;
        }

        if (cfg.isDiscordEmbedsEnabled()) {
            sendEmbed(item, "⚠️ Creative Item Picked Up", 0xFF9800,
                    List.of(Map.entry("Picked Up By", pickerName), Map.entry("Originally Dropped By", dropperName)),
                    () -> sendCreativeItemPickupSimple(pickerName, dropperName, item));
        } else {
            sendCreativeItemPickupSimple(pickerName, dropperName, item);
        }
    }

    private void sendCreativeItemPickupSimple(String pickerName, String dropperName, ItemStack item) {
        String time = cfg.getFormattedTime();
        String itemName = getItemDisplayName(item);
        int amount = item.getCount();

        String message = cfg.getMessage("discord.creative-item-pickup",
                "%picker%", pickerName,
                "%dropper%", dropperName,
                "%amount%", String.valueOf(amount),
                "%item%", itemName,
                "%material%", MinecraftApiHelper.materialName(item),
                TIME_PLACEHOLDER, time);
        sendToDiscord(message);
    }

    /**
     * Builds and sends an embed for an item-related admin action on the background
     * Discord executor thread. Snapshot the ItemStack on the caller thread first.
     */
    private void sendEmbed(ItemStack item, String title, Integer colorOverride,
            List<Map.Entry<String, String>> leadingFields, Runnable fallback) {
        if (!isWebhookConfigured()) {
            return;
        }

        ItemStack snapshot = item.copy();
        String embedJson;
        try {
            embedJson = buildEmbedJson(title, colorOverride, snapshot, MinecraftApiHelper.getItemData(snapshot),
                    leadingFields);
        } catch (Exception e) {
            if (cfg.isFallbackToSimple()) {
                fallback.run();
            } else if (cfg.isDebugEnabled()) {
                log.warn("Failed to build embed: " + e.getMessage());
            }
            return;
        }

        executor.execute(() -> postToWebhook(embedJson));
    }

    private String buildEmbedJson(String title, Integer colorOverride, ItemStack item,
            MinecraftApiHelper.ItemData itemData, List<Map.Entry<String, String>> leadingFields) {
        int colorInt = colorOverride != null ? colorOverride : parseEmbedColor();

        JsonObject embed = new JsonObject();
        embed.addProperty("title", title);
        embed.addProperty("color", colorInt);

        JsonObject thumbnail = new JsonObject();
        thumbnail.addProperty("url", itemData.imageUrl());
        embed.add("thumbnail", thumbnail);

        JsonArray fields = new JsonArray();
        for (Map.Entry<String, String> field : leadingFields) {
            fields.add(inlineField(field.getKey(), "**" + sanitize(field.getValue()) + "**"));
        }
        fields.add(inlineField("Item", "**" + sanitize(itemData.name()) + "**"));
        fields.add(inlineField("Amount", "**" + item.getCount() + "**"));

        if (cfg.isIncludeTechnicalDetails()) {
            fields.add(inlineField("Material ID", "`" + MinecraftApiHelper.materialName(item) + "`"));
        }

        String enchantments = getEnchantmentsString(item);
        if (!enchantments.isEmpty()) {
            fields.add(blockField("Enchantments", sanitize(enchantments)));
        }

        String customName = getCustomItemName(item);
        if (!customName.isEmpty()) {
            fields.add(inlineField("Custom Name", sanitize(customName)));
        }

        List<String> lore = getItemLore(item);
        if (!lore.isEmpty()) {
            String loreText = String.join("\n", lore);
            if (loreText.length() > MAX_LORE_LENGTH) {
                loreText = loreText.substring(0, MAX_LORE_LENGTH - 3) + "...";
            }
            fields.add(blockField("Lore", sanitize(loreText)));
        }

        embed.add("fields", fields);

        JsonObject footer = new JsonObject();
        footer.addProperty("text", cfg.getFormattedTime() + " • AdminWatchdog Fabric");
        embed.add("footer", footer);

        JsonArray embeds = new JsonArray();
        embeds.add(embed);
        JsonObject payload = new JsonObject();
        payload.add("embeds", embeds);
        return payload.toString();
    }

    private int parseEmbedColor() {
        String embedColor = cfg.getEmbedColor().replace("#", "");
        try {
            return Integer.parseInt(embedColor, 16);
        } catch (NumberFormatException e) {
            return 0x00d4aa;
        }
    }

    private JsonObject inlineField(String name, String value) {
        JsonObject field = new JsonObject();
        field.addProperty("name", name);
        field.addProperty("value", value);
        field.addProperty("inline", true);
        return field;
    }

    private JsonObject blockField(String name, String value) {
        JsonObject field = new JsonObject();
        field.addProperty("name", name);
        field.addProperty("value", value);
        field.addProperty("inline", false);
        return field;
    }

    private void postToWebhook(String jsonPayload) {
        if (!cfg.isDiscordEnabled() || !isWebhookConfigured()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < rateLimitedUntilMs) {
            suppressedErrorCount.incrementAndGet();
            return;
        }

        String webhookUrl = cfg.getWebhookUrl().trim();

        try {
            URL url = URI.create(webhookUrl).toURL();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();

            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "AdminWatchdog-Fabric/1.0");

            try (OutputStream os = connection.getOutputStream()) {
                os.write(jsonPayload.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            int responseCode = connection.getResponseCode();
            if (responseCode == 429) {
                long retryAfterMs = parseRetryAfterMs(connection.getHeaderField("Retry-After"));
                rateLimitedUntilMs = System.currentTimeMillis() + retryAfterMs;
                logThrottledWarning(cfg.getMessage("errors.webhook-failed", "%code%", "429")
                        + " (backing off for " + (retryAfterMs / 1000L) + "s)");
                return;
            }

            if (responseCode != 204 && responseCode != 200) {
                String errorMessage = cfg.getMessage("errors.webhook-failed", "%code%",
                        String.valueOf(responseCode));
                logThrottledWarning(errorMessage);

                if (cfg.isDebugEnabled()) {
                    log.warn("Failed JSON payload: " + jsonPayload);
                }
            }

        } catch (Exception e) {
            logThrottledWarning("Error sending Discord webhook: " + e.getMessage());
            if (cfg.isDebugEnabled()) {
                log.warn("Failed JSON payload: " + jsonPayload, e);
            }
        }
    }

    private long parseRetryAfterMs(String retryAfterHeader) {
        if (retryAfterHeader != null && !retryAfterHeader.isEmpty()) {
            try {
                double seconds = Double.parseDouble(retryAfterHeader.trim());
                if (seconds > 0) {
                    return Math.min(60_000L, (long) Math.ceil(seconds * 1000.0));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return 5_000L;
    }

    private void logThrottledWarning(String message) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogTimeMs >= ERROR_LOG_THROTTLE_MS) {
            lastErrorLogTimeMs = now;
            int suppressed = suppressedErrorCount.getAndSet(0);
            if (suppressed > 0) {
                log.warn(message + " (" + suppressed + " similar webhook errors suppressed)");
            } else {
                log.warn(message);
            }
        } else {
            suppressedErrorCount.incrementAndGet();
        }
    }

    private String getItemDisplayName(ItemStack item) {
        return MinecraftApiHelper.getItemDisplayName(item);
    }

    private String getEnchantmentsString(ItemStack item) {
        return MinecraftApiHelper.getEnchantments(item);
    }

    private String getCustomItemName(ItemStack item) {
        return MinecraftApiHelper.getCustomName(item);
    }

    private List<String> getItemLore(ItemStack item) {
        return MinecraftApiHelper.getLore(item);
    }

    private String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replaceAll("[\u0000-\u001F\u007F-\u009F]", "")
                .replaceAll("\u00A7[0-9a-fk-or]", "");
    }

    private String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() > MAX_MESSAGE_LENGTH) {
            return text.substring(0, MAX_MESSAGE_LENGTH - 3) + "...";
        }
        return text;
    }
}
