package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

public class ConfigManager {

    // Single home for the %placeholder% names used across logging/Discord/commands
    public static final String TIME_PLACEHOLDER = "%time%";
    public static final String PLAYER_PLACEHOLDER = "%player%";
    public static final String COMMAND_PLACEHOLDER = "%command%";
    public static final String SENDER_PLACEHOLDER = "%sender%";

    public static final int CURRENT_CONFIG_VERSION = 6;
    private static final String CONFIG_VERSION_KEY = "config-version";
    private static final Pattern COMPARATOR_ARG_PATTERN = Pattern.compile("^(>|<|>=|<=|==)-?\\d+(\\.\\d+)?$");

    private final Path configDir;
    private final Logger log;
    private final String modVersion;
    private final Function<String, String> canonicalNameResolver;
    private volatile YamlConfig config;
    private volatile YamlConfig messages;
    private volatile List<CompiledCustomResponse> playerResponses = List.of();
    private volatile List<CompiledCustomResponse> consoleResponses = List.of();

    private record CompiledCustomResponse(String key, String patternLower, String response, boolean advanced,
            String[] patArgs, Pattern[] argRegexes) {
    }

    public ConfigManager(Path configDir, Logger log, String modVersion) {
        this(configDir, log, modVersion, label -> null);
    }

    /**
     * @param canonicalNameResolver maps a typed command label (lowercase) to the command's canonical
     *                              registered name, or null if unknown. Called per command, on any thread.
     */
    public ConfigManager(Path configDir, Logger log, String modVersion,
            Function<String, String> canonicalNameResolver) {
        this.configDir = configDir;
        this.log = log;
        this.modVersion = modVersion;
        this.canonicalNameResolver = canonicalNameResolver;
        reloadConfigs();
    }

    public String getModVersion() {
        return modVersion;
    }

    public YamlConfig getConfig() {
        return config;
    }

    private void copyDefault(String name) throws IOException {
        Path target = configDir.resolve(name);
        if (Files.exists(target)) {
            return;
        }
        Files.createDirectories(configDir);
        try (InputStream in = defaultResource(name)) {
            Files.copy(in, target);
        }
    }

    private InputStream defaultResource(String name) throws IOException {
        InputStream in = ConfigManager.class.getResourceAsStream("/" + name);
        if (in == null) {
            throw new IOException("Missing bundled resource " + name);
        }
        return in;
    }

    private void loadMessages() {
        try {
            copyDefault("messages.yml");
            Path file = configDir.resolve("messages.yml");
            // Merge new keys from the shipped messages.yml so updates reach existing installs.
            try (InputStream defaults = defaultResource("messages.yml")) {
                YamlConfig.mergeMissing(file, defaults, null);
            } catch (IOException | RuntimeException e) {
                log.warn("Could not merge messages.yml defaults: {}", e.getMessage());
            }
            messages = YamlConfig.load(file);
        } catch (IOException | RuntimeException e) {
            log.error("Could not load messages.yml: {}", e.getMessage());
            if (messages == null) {
                messages = emptyConfig();
            }
        }
    }

    private YamlConfig emptyConfig() {
        try {
            return YamlConfig.load(new java.io.ByteArrayInputStream(new byte[0]));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void updateConfigIfNeeded() {
        try {
            copyDefault("config.yml");
            Path file = configDir.resolve("config.yml");
            config = YamlConfig.load(file);

            int currentVersion = config.getInt(CONFIG_VERSION_KEY, 0);
            if (currentVersion < CURRENT_CONFIG_VERSION) {
                log.info("Updating config from version {} to {}", currentVersion, CURRENT_CONFIG_VERSION);
                try (InputStream defaults = defaultResource("config.yml")) {
                    for (String key : YamlConfig.mergeMissing(file, defaults, CURRENT_CONFIG_VERSION)) {
                        log.info("Added new config key: {}", key);
                    }
                }
                config = YamlConfig.load(file);
                log.info("Config updated successfully to version {}", CURRENT_CONFIG_VERSION);
            } else if (currentVersion > CURRENT_CONFIG_VERSION) {
                log.warn("Config version ({}) is newer than mod version ({}). Some features may not work correctly.",
                        currentVersion, CURRENT_CONFIG_VERSION);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Failed to load/update config: {}", e.getMessage(), e);
            if (config == null) {
                config = emptyConfig();
            }
        }
    }

    public void reloadConfigs() {
        updateConfigIfNeeded();
        loadMessages();
        compileCustomResponses();
    }

    public String getMessage(String path) {
        return messages.getString(path, "Message not found: " + path);
    }

    public String getMessage(String path, String... placeholders) {
        String message = getMessage(path);
        for (int i = 0; i < placeholders.length; i += 2) {
            if (i + 1 < placeholders.length) {
                message = message.replace(placeholders[i], placeholders[i + 1]);
            }
        }
        return message;
    }

    public Component getMessageComponent(String path, String... placeholders) {
        String message = getMessage(path, placeholders);
        return deserializeConfiguredMessage(message);
    }

    public Component deserializeConfiguredMessage(String message) {
        if (message == null || message.isEmpty()) {
            return Component.empty();
        }

        return MiniText.parse(message);
    }

    public String getFormattedTime() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern(getTimeFormat()));
    }

    public String getTimeFormat() {
        return config.getString("general.time-format", "yyyy-MM-dd HH:mm:ss");
    }

    public boolean isOpsMonitoringEnabled() {
        return config.getBoolean("monitoring.ops", true);
    }

    public boolean isPermissionMonitoringEnabled() {
        return config.getBoolean("monitoring.permissions.enabled", true);
    }

    public List<String> getMonitoredPermissions() {
        return config.getStringList("monitoring.permissions.list");
    }

    public boolean isConsoleMonitoringEnabled() {
        return config.getBoolean("monitoring.console", true);
    }

    public boolean isGamemodeMonitoringEnabled() {
        return config.getBoolean("monitoring.gamemode-changes", true);
    }

    public boolean isCreativeInventoryMonitoringEnabled() {
        return config.getBoolean("monitoring.creative-inventory.enabled", true);
    }

    public boolean isCreativeInventoryOpsOnly() {
        return config.getBoolean("monitoring.creative-inventory.ops-only", false);
    }

    public boolean isCreativeInventoryPermissionsOnly() {
        return config.getBoolean("monitoring.creative-inventory.permissions-only", false);
    }

    public boolean isCreativeInventoryDetailedLogging() {
        return config.getBoolean("monitoring.creative-inventory.detailed-logging", true);
    }

    public boolean isCreativeItemDropMonitoringEnabled() {
        return config.getBoolean("monitoring.creative-item-drops.enabled", true);
    }

    public boolean isCreativeItemDropTrackPickup() {
        return config.getBoolean("monitoring.creative-item-drops.track-pickup", true);
    }

    public int getCreativeItemDropTrackingDuration() {
        return config.getInt("monitoring.creative-item-drops.tracking-duration", 300);
    }

    public boolean isAllCommandsMonitoringEnabled() {
        return config.getBoolean("monitoring.all-commands", false);
    }

    public boolean isWorldEditMonitoringEnabled() {
        return config.getBoolean("monitoring.worldedit-commands", true);
    }

    public List<String> getMonitoredPlugins() {
        return config.getStringList("monitoring.by-plugin");
    }

    public boolean isCommandBlacklisted(String command, boolean isConsole) {
        if (!config.getBoolean("monitoring.command-blacklist.enabled", true)) {
            return false;
        }

        String section = isConsole ? "monitoring.command-blacklist.console" : "monitoring.command-blacklist.player";
        List<String> blacklist = config.getStringList(section);

        // Fallback to old format if new format not found
        if (blacklist.isEmpty()) {
            List<String> legacy = config.getStringList("monitoring.command-blacklist.commands");
            return getCommandVariants(command).stream()
                    .anyMatch(variant -> legacy.stream()
                            .anyMatch(cmd -> variant.toLowerCase().startsWith("/" + cmd.toLowerCase())));
        }

        return getCommandVariants(command).stream()
                .anyMatch(variant -> blacklist.stream()
                        .anyMatch(cmd -> variant.toLowerCase().startsWith("/" + cmd.toLowerCase())));
    }

    /**
     * Returns candidate command strings to match against: the command as typed,
     * plus a variant whose first word (the label) is replaced by the command's
     * canonical registered name. This lets config entries (custom responses,
     * blacklist) match every alias of a command — e.g. a "lp" pattern also
     * matches "/luckperms user Steve", and vice versa. WorldEdit-style "//"
     * commands are already fully handled by monitoring and need no expansion.
     */
    public List<String> getCommandVariants(String command) {
        List<String> variants = new ArrayList<>();
        variants.add(command);

        if (command.startsWith("//")) {
            return variants;
        }

        String clean = command.replaceFirst("^/+", "");
        int space = clean.indexOf(' ');
        String label = (space == -1 ? clean : clean.substring(0, space));
        String rest = space == -1 ? "" : clean.substring(space);

        try {
            String lower = label.toLowerCase();
            String primary = canonicalNameResolver.apply(lower);
            if (primary != null && !primary.equalsIgnoreCase(lower)) {
                String prefix = command.startsWith("/") ? "/" : "";
                variants.add(prefix + primary.toLowerCase() + rest);
            }
        } catch (Exception ignored) {
        }
        return variants;
    }

    public boolean isDiscordEnabled() {
        return config.getBoolean("discord.enabled", true);
    }

    public String getWebhookUrl() {
        return config.getString("discord.webhook-url", "");
    }

    public boolean isDiscordBatchingEnabled() {
        return config.getBoolean("discord.batching.enabled", true);
    }

    public int getDiscordBatchIntervalMs() {
        return Math.max(250, config.getInt("discord.batching.interval-ms", 1000));
    }

    public int getDiscordBatchMaxMessages() {
        return Math.max(1, config.getInt("discord.batching.max-messages", 10));
    }

    public int getDiscordBatchMaxCombinedLength() {
        return Math.max(200, config.getInt("discord.batching.max-combined-length", 1800));
    }

    public boolean isDiscordEmbedsEnabled() {
        return config.getBoolean("discord.embeds.enabled", true);
    }

    public boolean isCreativeInventoryEmbedsEnabled() {
        return config.getBoolean("discord.embeds.creative-inventory", true);
    }

    public String getEmbedColor() {
        return config.getString("discord.embeds.color", "#00d4aa");
    }

    public boolean isIncludeTechnicalDetails() {
        return config.getBoolean("discord.embeds.include-technical-details", true);
    }

    public boolean isFallbackToSimple() {
        return config.getBoolean("discord.embeds.fallback-to-simple", true);
    }

    public boolean isFileLoggingEnabled() {
        return config.getBoolean("logging.file-logging", true);
    }

    public int getMaxLogFileSizeMb() {
        return config.getInt("logging.max-file-size", 10);
    }

    public int getKeepOldLogs() {
        return config.getInt("logging.keep-old-logs", 5);
    }

    public boolean isDatabaseLoggingEnabled() {
        return config.getBoolean("logging.database-logging", true);
    }

    public int getDatabaseRetentionDays() {
        return config.getInt("logging.database-retention-days", 30);
    }

    public boolean isCustomResponseRateLimitEnabled() {
        return config.getBoolean("custom-responses.rate-limit.enabled", true);
    }

    public int getCustomResponseRateLimitMax() {
        return Math.max(1, config.getInt("custom-responses.rate-limit.max-triggers", 5));
    }

    public int getCustomResponseRateLimitWindowSeconds() {
        return Math.max(1, config.getInt("custom-responses.rate-limit.window-seconds", 60));
    }

    public boolean isDebugEnabled() {
        return config.getBoolean("general.debug", false);
    }

    public String getPrefix(String type) {
        return getMessage("prefixes." + type, "");
    }

    public boolean isUpdateCheckerEnabled() {
        return config.getBoolean("update-checker.enabled", true);
    }

    public boolean isUpdateNotificationDiscordEnabled() {
        return config.getBoolean("update-checker.discord-notifications", true);
    }

    private void compileCustomResponses() {
        this.playerResponses = compileSection("custom-responses.player", true);
        this.consoleResponses = compileSection("custom-responses.console", false);
    }

    private List<CompiledCustomResponse> compileSection(String sectionPath, boolean fallbackToRoot) {
        String section = sectionPath;
        if (config.getKeys(section).isEmpty() && fallbackToRoot) {
            section = "custom-responses";
        }
        if (config.getKeys(section).isEmpty()) {
            return List.of();
        }

        final String targetSection = section;
        List<String> keys = config.getKeys(targetSection).stream()
                .filter(key -> !key.equalsIgnoreCase("enabled")
                        && !key.equalsIgnoreCase("suppress-normal-logging")
                        && !key.equalsIgnoreCase("rate-limit")
                        && !key.equalsIgnoreCase("player")
                        && !key.equalsIgnoreCase("console")
                        && config.getKeys(targetSection + "." + key).isEmpty()
                        && config.contains(targetSection + "." + key))
                .sorted((a, b) -> {
                    int aWords = a.trim().split("\\s+").length;
                    int bWords = b.trim().split("\\s+").length;
                    if (aWords != bWords) {
                        return Integer.compare(bWords, aWords);
                    }
                    boolean aHasWildcard = isAdvancedPattern(a);
                    boolean bHasWildcard = isAdvancedPattern(b);
                    if (aHasWildcard != bHasWildcard) {
                        return aHasWildcard ? -1 : 1;
                    }
                    return 0;
                })
                .toList();

        List<CompiledCustomResponse> compiled = new ArrayList<>(keys.size());
        for (String key : keys) {
            String response = config.getString(targetSection + "." + key, "");
            if (response.isEmpty()) {
                continue;
            }
            String patternLower = key.toLowerCase().trim();
            boolean advanced = isAdvancedPattern(patternLower);
            String[] patArgs = patternLower.split("\\s+");
            Pattern[] argRegexes = new Pattern[patArgs.length];
            if (advanced) {
                for (int i = 0; i < patArgs.length; i++) {
                    String pWord = patArgs[i];
                    if (!pWord.equals("*") && pWord.contains("*")) {
                        String regex = "^" + Pattern.quote(pWord).replace("*", "\\E.*\\Q") + "$";
                        argRegexes[i] = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
                    }
                }
            }
            compiled.add(new CompiledCustomResponse(key, patternLower, response, advanced, patArgs, argRegexes));
        }
        return List.copyOf(compiled);
    }

    /**
     * Finds a matching custom response for a command, with wildcard support.
     * Patterns:
     * - Simple: "lp" matches "/lp" only
     * - Subcommand: "lp user" matches "/lp user ..."
     * - Wildcards: "lp user * permission set *" where * matches any single argument
     *
     * @param command   The full command (e.g., "/lp user Steve permission set *")
     * @param isConsole Whether this is a console command
     * @return Map entry with pattern key and response value, or null if no match
     */
    public Map.Entry<String, String> findMatchingCustomResponse(String command, boolean isConsole) {
        List<CompiledCustomResponse> entries = isConsole ? consoleResponses : playerResponses;
        if (entries.isEmpty()) {
            return null;
        }

        String cleanCommand = command.toLowerCase().replaceFirst("^/", "");
        List<String> variants = getCommandVariants(cleanCommand);

        boolean debug = isDebugEnabled();
        if (debug) {
            log.info("Matching " + (isConsole ? "console" : "player") + " command: '" + cleanCommand + "'");
        }

        for (CompiledCustomResponse entry : entries) {
            boolean matches = variants.stream().anyMatch(variant -> entry.advanced()
                    ? matchesAdvancedPattern(variant, entry.patArgs(), entry.argRegexes())
                    : variant.equals(entry.patternLower()) || variant.startsWith(entry.patternLower() + " "));

            if (debug) {
                log.info("Testing pattern '" + entry.patternLower() + "': " + matches);
            }

            if (matches) {
                if (debug) {
                    log.info("Matched pattern: " + entry.patternLower());
                }
                return new AbstractMap.SimpleEntry<>(entry.key(), entry.response());
            }
        }

        return null;
    }

    private boolean isAdvancedPattern(String pattern) {
        return pattern.contains("*") || pattern.contains(">") || pattern.contains("<") || pattern.contains("==");
    }

    private boolean matchesAdvancedPattern(String command, String[] patArgs, Pattern[] argRegexes) {
        String[] cmdArgs = command.trim().split("\\s+");

        if (cmdArgs.length < patArgs.length) {
            return false;
        }

        for (int i = 0; i < patArgs.length; i++) {
            String pWord = patArgs[i];
            String cWord = cmdArgs[i];

            if (pWord.equals("*")) {
                continue;
            } else if (COMPARATOR_ARG_PATTERN.matcher(pWord).matches()) {
                try {
                    double cValue = Double.parseDouble(cWord);
                    if (pWord.startsWith(">=")) {
                        double pValue = Double.parseDouble(pWord.substring(2));
                        if (!(cValue >= pValue)) return false;
                    } else if (pWord.startsWith("<=")) {
                        double pValue = Double.parseDouble(pWord.substring(2));
                        if (!(cValue <= pValue)) return false;
                    } else if (pWord.startsWith("==")) {
                        double pValue = Double.parseDouble(pWord.substring(2));
                        if (!(cValue == pValue)) return false;
                    } else if (pWord.startsWith(">")) {
                        double pValue = Double.parseDouble(pWord.substring(1));
                        if (!(cValue > pValue)) return false;
                    } else if (pWord.startsWith("<")) {
                        double pValue = Double.parseDouble(pWord.substring(1));
                        if (!(cValue < pValue)) return false;
                    } else {
                        return false;
                    }
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if (argRegexes[i] != null) {
                if (!argRegexes[i].matcher(cWord).matches()) {
                    return false;
                }
            } else if (!pWord.equalsIgnoreCase(cWord)) {
                return false;
            }
        }

        return true;
    }

    public boolean isCustomCommandResponsesEnabled() {
        return config.getBoolean("custom-responses.enabled", false);
    }

    public boolean isSuppressNormalLoggingEnabled() {
        return config.getBoolean("custom-responses.suppress-normal-logging", false);
    }
}