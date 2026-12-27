package com.github.tejaslamba2006.adminwatchdog;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public class ConfigManager {

    // Single home for the %placeholder% names used across logging/Discord/commands
    public static final String TIME_PLACEHOLDER = "%time%";
    public static final String PLAYER_PLACEHOLDER = "%player%";
    public static final String COMMAND_PLACEHOLDER = "%command%";
    public static final String SENDER_PLACEHOLDER = "%sender%";

    private static final int CURRENT_CONFIG_VERSION = 6;
    private static final String CONFIG_VERSION_KEY = "config-version";
    private static final Pattern COMPARATOR_ARG_PATTERN = Pattern.compile("^(>|<|>=|<=|==)-?\\d+(\\.\\d+)?$");

    private final AdminWatchdog plugin;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private FileConfiguration messagesConfig;
    private File messagesFile;
    private volatile List<CompiledCustomResponse> playerResponses = List.of();
    private volatile List<CompiledCustomResponse> consoleResponses = List.of();

    private record CompiledCustomResponse(String key, String patternLower, String response, boolean advanced,
            String[] patArgs, Pattern[] argRegexes) {
    }

    public ConfigManager(AdminWatchdog plugin) {
        this.plugin = plugin;
        updateConfigIfNeeded();
        loadMessages();
        compileCustomResponses();
    }

    private void loadMessages() {
        messagesFile = new File(plugin.getDataFolder(), "messages.yml");
        if (!messagesFile.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        messagesConfig = YamlConfiguration.loadConfiguration(messagesFile);

        // Merge new keys from the shipped messages.yml so plugin updates
        // (e.g. the %plugin% placeholder) reach existing installs.
        InputStream defaultsStream = plugin.getResource("messages.yml");
        if (defaultsStream != null) {
            messagesConfig.setDefaults(YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(defaultsStream, java.nio.charset.StandardCharsets.UTF_8)));
            messagesConfig.options().copyDefaults(true);
            try {
                messagesConfig.save(messagesFile);
            } catch (IOException e) {
                plugin.getLogger().warning("Could not merge messages.yml defaults: " + e.getMessage());
            }
        }
    }

    private void updateConfigIfNeeded() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();

        int currentVersion = plugin.getConfig().getInt(CONFIG_VERSION_KEY, 0);

        if (currentVersion < CURRENT_CONFIG_VERSION) {
            plugin.getLogger().info("Updating config from version " + currentVersion + " to " + CURRENT_CONFIG_VERSION);
            updateConfig();
        } else if (currentVersion > CURRENT_CONFIG_VERSION) {
            plugin.getLogger().warning("Config version (" + currentVersion + ") is newer than plugin version ("
                    + CURRENT_CONFIG_VERSION + "). Some features may not work correctly.");
        }
    }

    private void updateConfig() {
        try {
            FileConfiguration currentConfig = plugin.getConfig();

            InputStream defaultConfigStream = plugin.getResource("config.yml");
            if (defaultConfigStream == null) {
                plugin.getLogger().warning("Could not find default config.yml in plugin jar!");
                return;
            }

            YamlConfiguration defaultConfig = YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(defaultConfigStream, java.nio.charset.StandardCharsets.UTF_8));

            addMissingKeys(currentConfig, defaultConfig, "");

            currentConfig.set(CONFIG_VERSION_KEY, CURRENT_CONFIG_VERSION);

            plugin.saveConfig();
            plugin.getLogger().info("Config updated successfully to version " + CURRENT_CONFIG_VERSION);

            defaultConfigStream.close();
        } catch (Exception e) {
            plugin.getLogger().severe("Failed to update config: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void addMissingKeys(FileConfiguration current, FileConfiguration defaults, String path) {
        Set<String> defaultKeys = defaults.getConfigurationSection(path.isEmpty() ? "" : path) != null
                ? defaults.getConfigurationSection(path.isEmpty() ? "" : path).getKeys(false)
                : defaults.getKeys(false);

        for (String key : defaultKeys) {
            String fullPath = path.isEmpty() ? key : path + "." + key;

            if (defaults.isConfigurationSection(fullPath)) {
                if (!current.isConfigurationSection(fullPath)) {
                    current.createSection(fullPath);
                }
                addMissingKeys(current, defaults, fullPath);
            } else {
                if (!current.contains(fullPath)) {
                    Object defaultValue = defaults.get(fullPath);
                    current.set(fullPath, defaultValue);
                    plugin.getLogger().info("Added new config key: " + fullPath + " = " + defaultValue);
                }
            }
        }
    }

    public void reloadConfigs() {
        updateConfigIfNeeded();
        loadMessages();
        compileCustomResponses();
    }

    public String getMessage(String path) {
        return messagesConfig.getString(path, "Message not found: " + path);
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

        return miniMessage.deserialize(message);
    }

    public String getFormattedTime() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern(getTimeFormat()));
    }

    public String getTimeFormat() {
        return plugin.getConfig().getString("general.time-format", "yyyy-MM-dd HH:mm:ss");
    }

    public boolean isOpsMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.ops", true);
    }

    public boolean isPermissionMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.permissions.enabled", true);
    }

    public List<String> getMonitoredPermissions() {
        return plugin.getConfig().getStringList("monitoring.permissions.list");
    }

    public boolean isConsoleMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.console", true);
    }

    public boolean isGamemodeMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.gamemode-changes", true);
    }

    public boolean isVanishMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.vanish-changes", true);
    }

    public boolean isCreativeInventoryMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.creative-inventory.enabled", true);
    }

    public boolean isCreativeInventoryOpsOnly() {
        return plugin.getConfig().getBoolean("monitoring.creative-inventory.ops-only", false);
    }

    public boolean isCreativeInventoryPermissionsOnly() {
        return plugin.getConfig().getBoolean("monitoring.creative-inventory.permissions-only", false);
    }

    public boolean isCreativeInventoryDetailedLogging() {
        return plugin.getConfig().getBoolean("monitoring.creative-inventory.detailed-logging", true);
    }

    public boolean isCreativeItemDropMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.creative-item-drops.enabled", true);
    }

    public boolean isCreativeItemDropTrackPickup() {
        return plugin.getConfig().getBoolean("monitoring.creative-item-drops.track-pickup", true);
    }

    public int getCreativeItemDropTrackingDuration() {
        return plugin.getConfig().getInt("monitoring.creative-item-drops.tracking-duration", 300);
    }

    public boolean isAllCommandsMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.all-commands", false);
    }

    public boolean isWorldEditMonitoringEnabled() {
        return plugin.getConfig().getBoolean("monitoring.worldedit-commands", true);
    }

    public List<String> getMonitoredPlugins() {
        return plugin.getConfig().getStringList("monitoring.by-plugin");
    }

    public boolean isCommandBlacklisted(String command, boolean isConsole) {
        if (!plugin.getConfig().getBoolean("monitoring.command-blacklist.enabled", true)) {
            return false;
        }

        String section = isConsole ? "monitoring.command-blacklist.console" : "monitoring.command-blacklist.player";
        List<String> blacklist = plugin.getConfig().getStringList(section);

        // Fallback to old format if new format not found
        if (blacklist.isEmpty()) {
            List<String> legacy = plugin.getConfig().getStringList("monitoring.command-blacklist.commands");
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
            org.bukkit.command.Command mapped = plugin.getServer().getCommandMap()
                    .getCommand(label.toLowerCase());
            if (mapped != null) {
                String primary = mapped.getName().toLowerCase();
                if (!primary.equals(label.toLowerCase())) {
                    String prefix = command.startsWith("/") ? "/" : "";
                    variants.add(prefix + primary + rest);
                }
            }
        } catch (Exception ignored) {
        }
        return variants;
    }

    public boolean isDiscordEnabled() {
        return plugin.getConfig().getBoolean("discord.enabled", true);
    }

    public String getWebhookUrl() {
        return plugin.getConfig().getString("discord.webhook-url", "");
    }

    public boolean isDiscordBatchingEnabled() {
        return plugin.getConfig().getBoolean("discord.batching.enabled", true);
    }

    public int getDiscordBatchIntervalMs() {
        return Math.max(250, plugin.getConfig().getInt("discord.batching.interval-ms", 1000));
    }

    public int getDiscordBatchMaxMessages() {
        return Math.max(1, plugin.getConfig().getInt("discord.batching.max-messages", 10));
    }

    public int getDiscordBatchMaxCombinedLength() {
        return Math.max(200, plugin.getConfig().getInt("discord.batching.max-combined-length", 1800));
    }

    public boolean isDiscordEmbedsEnabled() {
        return plugin.getConfig().getBoolean("discord.embeds.enabled", true);
    }

    public boolean isCreativeInventoryEmbedsEnabled() {
        return plugin.getConfig().getBoolean("discord.embeds.creative-inventory", true);
    }

    public String getEmbedColor() {
        return plugin.getConfig().getString("discord.embeds.color", "#00d4aa");
    }

    public boolean isIncludeTechnicalDetails() {
        return plugin.getConfig().getBoolean("discord.embeds.include-technical-details", true);
    }

    public boolean isFallbackToSimple() {
        return plugin.getConfig().getBoolean("discord.embeds.fallback-to-simple", true);
    }

    public boolean isFileLoggingEnabled() {
        return plugin.getConfig().getBoolean("logging.file-logging", true);
    }

    public int getMaxLogFileSizeMb() {
        return plugin.getConfig().getInt("logging.max-file-size", 10);
    }

    public int getKeepOldLogs() {
        return plugin.getConfig().getInt("logging.keep-old-logs", 5);
    }

    public boolean isDatabaseLoggingEnabled() {
        return plugin.getConfig().getBoolean("logging.database-logging", true);
    }

    public int getDatabaseRetentionDays() {
        return plugin.getConfig().getInt("logging.database-retention-days", 30);
    }

    public boolean isCustomResponseRateLimitEnabled() {
        return plugin.getConfig().getBoolean("custom-responses.rate-limit.enabled", true);
    }

    public int getCustomResponseRateLimitMax() {
        return Math.max(1, plugin.getConfig().getInt("custom-responses.rate-limit.max-triggers", 5));
    }

    public int getCustomResponseRateLimitWindowSeconds() {
        return Math.max(1, plugin.getConfig().getInt("custom-responses.rate-limit.window-seconds", 60));
    }

    public boolean isDebugEnabled() {
        return plugin.getConfig().getBoolean("general.debug", false);
    }

    public String getPrefix(String type) {
        return getMessage("prefixes." + type, "");
    }

    public boolean isUpdateCheckerEnabled() {
        return plugin.getConfig().getBoolean("update-checker.enabled", true);
    }

    public boolean isUpdateNotificationDiscordEnabled() {
        return plugin.getConfig().getBoolean("update-checker.discord-notifications", true);
    }

    private void compileCustomResponses() {
        this.playerResponses = compileSection("custom-responses.player", true);
        this.consoleResponses = compileSection("custom-responses.console", false);
    }

    private List<CompiledCustomResponse> compileSection(String sectionPath, boolean fallbackToRoot) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection(sectionPath);
        if (section == null && fallbackToRoot) {
            section = plugin.getConfig().getConfigurationSection("custom-responses");
        }
        if (section == null) {
            return List.of();
        }

        ConfigurationSection targetSection = section;
        List<String> keys = targetSection.getKeys(false).stream()
                .filter(key -> !key.equalsIgnoreCase("enabled")
                        && !key.equalsIgnoreCase("suppress-normal-logging")
                        && !key.equalsIgnoreCase("rate-limit")
                        && !key.equalsIgnoreCase("player")
                        && !key.equalsIgnoreCase("console")
                        && !targetSection.isConfigurationSection(key))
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
            String response = targetSection.getString(key, "");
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
            plugin.getLogger()
                    .info("Matching " + (isConsole ? "console" : "player") + " command: '" + cleanCommand + "'");
        }

        for (CompiledCustomResponse entry : entries) {
            boolean matches = variants.stream().anyMatch(variant -> entry.advanced()
                    ? matchesAdvancedPattern(variant, entry.patArgs(), entry.argRegexes())
                    : variant.equals(entry.patternLower()) || variant.startsWith(entry.patternLower() + " "));

            if (debug) {
                plugin.getLogger().info("Testing pattern '" + entry.patternLower() + "': " + matches);
            }

            if (matches) {
                if (debug) {
                    plugin.getLogger().info("Matched pattern: " + entry.patternLower());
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
        return plugin.getConfig().getBoolean("custom-responses.enabled", false);
    }

    public boolean isSuppressNormalLoggingEnabled() {
        return plugin.getConfig().getBoolean("custom-responses.suppress-normal-logging", false);
    }
}