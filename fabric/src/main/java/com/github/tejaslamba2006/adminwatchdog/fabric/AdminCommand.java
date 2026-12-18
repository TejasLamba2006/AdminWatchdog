package com.github.tejaslamba2006.adminwatchdog.fabric;

import com.github.tejaslamba2006.adminwatchdog.fabric.service.ConfigManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.permissions.PermissionLevel;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

/** Brigadier port of the Paper "/adminwatchdog" command (aliases aw, awdog). */
final class AdminCommand {

    private AdminCommand() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (String root : new String[] { "adminwatchdog", "aw", "awdog" }) {
            LiteralArgumentBuilder<CommandSourceStack> builder = LiteralArgumentBuilder.<CommandSourceStack>literal(root)
                    .executes(ctx -> send(ctx, cfg -> cfg.getMessageComponent("commands.usage")));
            for (String sub : new String[] { "version", "v", "ver" }) {
                builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal(sub).executes(AdminCommand::version));
            }
            for (String sub : new String[] { "reload", "rl" }) {
                builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal(sub).executes(AdminCommand::reload));
            }
            for (String sub : new String[] { "update", "checkupdate" }) {
                builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal(sub).executes(AdminCommand::update));
            }
            for (String sub : new String[] { "history", "hist" }) {
                builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal(sub)
                        .executes(ctx -> send(ctx, cfg -> cfg.getMessageComponent("history.usage")))
                        .then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("player", CommandCompat.word())
                                .suggests(CommandCompat.playerNames())
                                .executes(ctx -> history(ctx, 10))
                                .then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("limit", CommandCompat.word())
                                        .executes(ctx -> history(ctx, parseLimit(CommandCompat.getString(ctx, "limit")))))));
            }
            dispatcher.register(builder);
        }
    }

    private static int parseLimit(String raw) {
        try {
            return Math.max(1, Math.min(50, Integer.parseInt(raw)));
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    /** Same defaults as plugin.yml: version is open, everything else is "default: op" (any op level). */
    private static boolean allowed(CommandSourceStack source, String node) {
        return source.checkPermission(Identifier.fromNamespaceAndPath(AdminWatchdogMod.MOD_ID, node),
                PermissionLevel.MODERATORS);
    }

    private static int send(CommandContext<CommandSourceStack> ctx, Function<ConfigManager, Component> message) {
        ctx.getSource().sendSystemMessage(message.apply(cfg()));
        return 1;
    }

    private static ConfigManager cfg() {
        return AdminWatchdogMod.getInstance().getConfigManager();
    }

    private static int denied(CommandContext<CommandSourceStack> ctx) {
        return send(ctx, cfg -> cfg.getMessageComponent("commands.no-permission"));
    }

    /** Async results come back on the server thread. */
    private static void sendLater(CommandSourceStack source, Component message) {
        source.getServer().execute(() -> source.sendSystemMessage(message));
    }

    private static int version(CommandContext<CommandSourceStack> ctx) {
        return send(ctx, cfg -> cfg.getMessageComponent("commands.version", "%version%", cfg.getModVersion()));
    }

    private static int reload(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!allowed(source, "reload")) {
            return denied(ctx);
        }
        AdminWatchdogMod mod = AdminWatchdogMod.getInstance();
        try {
            mod.getConfigManager().reloadConfigs();
            mod.getDiscordManager().reload();
            source.sendSystemMessage(mod.getConfigManager().getMessageComponent("commands.reload-success"));
        } catch (Exception e) {
            source.sendSystemMessage(mod.getConfigManager().getMessageComponent("commands.reload-failed"));
            AdminWatchdogMod.LOGGER.error("Error reloading config: {}", e.getMessage());
        }
        return 1;
    }

    private static int update(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!allowed(source, "update.check")) {
            return denied(ctx);
        }
        AdminWatchdogMod mod = AdminWatchdogMod.getInstance();
        ConfigManager cfg = mod.getConfigManager();
        source.sendSystemMessage(cfg.getMessageComponent("update.check-start"));

        mod.getUpdateChecker().checkForUpdatesSync().thenAccept(result -> {
            if (result.hasError()) {
                sendLater(source, cfg.getMessageComponent("update.check-failed", "%error%", result.getError()));
            } else if (result.isUpdateAvailable()) {
                sendLater(source, cfg.getMessageComponent("update.available",
                        "%current%", result.getCurrentVersion(), "%latest%", result.getLatestVersion()));
                sendLater(source, cfg.getMessageComponent("update.download", "%download%", result.getDownloadUrl()));
            } else {
                sendLater(source, cfg.getMessageComponent("update.up-to-date", "%current%", result.getCurrentVersion()));
            }
        }).exceptionally(ex -> {
            sendLater(source, cfg.getMessageComponent("update.check-failed", "%error%", String.valueOf(ex.getMessage())));
            return null;
        });
        return 1;
    }

    private static int history(CommandContext<CommandSourceStack> ctx, int limit) {
        CommandSourceStack source = ctx.getSource();
        if (!allowed(source, "history")) {
            return denied(ctx);
        }
        AdminWatchdogMod mod = AdminWatchdogMod.getInstance();
        ConfigManager cfg = mod.getConfigManager();
        String target = CommandCompat.getString(ctx, "player");

        mod.getAuditLogStorage().getRecentEntries(target, limit).thenAccept(entries -> {
            if (entries.isEmpty()) {
                sendLater(source, cfg.getMessageComponent("history.none", "%player%", target));
                return;
            }

            sendLater(source, cfg.getMessageComponent("history.header",
                    "%player%", target, "%count%", String.valueOf(entries.size())));

            DateTimeFormatter timeFormat = DateTimeFormatter.ofPattern(cfg.getTimeFormat())
                    .withZone(ZoneId.systemDefault());
            for (var entry : entries) {
                sendLater(source, cfg.getMessageComponent("history.entry",
                        ConfigManager.TIME_PLACEHOLDER, timeFormat.format(Instant.ofEpochMilli(entry.timestamp())),
                        "%type%", entry.type(),
                        "%detail%", entry.detail()));
            }
        }).exceptionally(ex -> {
            sendLater(source, cfg.getMessageComponent("history.failed", "%error%", String.valueOf(ex.getMessage())));
            return null;
        });
        return 1;
    }
}
