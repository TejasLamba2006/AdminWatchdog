package com.github.tejaslamba2006.adminwatchdog.fabric;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;

import java.util.Locale;

/** Argument helpers that differ between Minecraft versions (26.3 variant: plain Brigadier types). */
final class CommandCompat {
    private CommandCompat() {
    }

    static ArgumentType<String> word() {
        return StringArgumentType.word();
    }

    static String getString(CommandContext<?> ctx, String name) {
        return StringArgumentType.getString(ctx, name);
    }

    static SuggestionProvider<CommandSourceStack> playerNames() {
        return (ctx, sb) -> {
            for (String name : ctx.getSource().getServer().getPlayerList().getPlayerNamesArray()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(sb.getRemainingLowerCase())) {
                    sb.suggest(name);
                }
            }
            return sb.buildFuture();
        };
    }
}
