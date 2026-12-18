package com.github.tejaslamba2006.adminwatchdog.fabric;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion;

import java.util.Locale;

/**
 * Argument helpers that differ between Minecraft versions. 26.4 variant: the command tree may only contain
 * SerializableArgument types and CustomSuggestion providers, so plain Brigadier types are rejected at startup.
 */
final class CommandCompat {
    private CommandCompat() {
    }

    static ArgumentType<String> word() {
        return StringArgument.word();
    }

    static String getString(CommandContext<?> ctx, String name) {
        return StringArgument.getString(ctx, name);
    }

    static SuggestionProvider<CommandSourceStack> playerNames() {
        ServerOnlyCustomSuggestion suggestion = (server, ctx, sb) -> {
            for (String name : server.getPlayerList().getPlayerNamesArray()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(sb.getRemainingLowerCase())) {
                    sb.suggest(name);
                }
            }
            return sb.buildFuture();
        };
        return suggestion.toBrigadier();
    }
}
