package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Minimal MiniMessage subset for messages.yml: colors (named or #rrggbb), bold, italic,
 * underlined, strikethrough, obfuscated, reset, and click:open_url/run_command/suggest_command/
 * copy_to_clipboard. Unknown tags are kept as literal text.
 */
final class MiniText {

    private record Open(String name, Style previous) {
    }

    private MiniText() {
    }

    static Component parse(String input) {
        MutableComponent root = Component.empty();
        Deque<Open> stack = new ArrayDeque<>();
        Style style = Style.EMPTY;
        StringBuilder text = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            int end = c == '<' ? findTagEnd(input, i) : -1;
            if (end < 0) {
                text.append(c);
                i++;
                continue;
            }
            String body = input.substring(i + 1, end);
            boolean closing = body.startsWith("/");
            List<String> parts = split(closing ? body.substring(1) : body);
            String name = parts.get(0).toLowerCase();
            Style next = closing ? null : apply(style, name, parts);
            if (closing) {
                Open match = null;
                for (Open o : stack) {
                    if (o.name.equals(name)) {
                        match = o;
                        break;
                    }
                }
                if (match == null) {
                    text.append(c);
                    i++;
                    continue;
                }
                flush(root, text, style);
                while (true) {
                    Open o = stack.pop();
                    style = o.previous;
                    if (o == match) {
                        break;
                    }
                }
            } else if (next == null) {
                text.append(c);
                i++;
                continue;
            } else {
                flush(root, text, style);
                if (name.equals("reset")) {
                    stack.clear();
                    style = Style.EMPTY;
                } else {
                    stack.push(new Open(name, style));
                    style = next;
                }
            }
            i = end + 1;
        }
        flush(root, text, style);
        return root;
    }

    private static void flush(MutableComponent root, StringBuilder text, Style style) {
        if (!text.isEmpty()) {
            root.append(Component.literal(text.toString()).setStyle(style));
            text.setLength(0);
        }
    }

    /** Index of the '>' closing the tag starting at {@code start}, honoring quotes; -1 if none. */
    private static int findTagEnd(String s, int start) {
        char quote = 0;
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '>') {
                return i > start + 1 ? i : -1;
            } else if (c == '<') {
                return -1;
            }
        }
        return -1;
    }

    private static List<String> split(String body) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (char c : body.toCharArray()) {
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == ':') {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    /** Style after applying the tag, or null if the tag is unknown. */
    private static Style apply(Style s, String name, List<String> parts) {
        switch (name) {
            case "bold", "b":
                return s.withBold(true);
            case "italic", "i", "em":
                return s.withItalic(true);
            case "underlined", "u":
                return s.withUnderlined(true);
            case "strikethrough", "st":
                return s.withStrikethrough(true);
            case "obfuscated", "obf":
                return s.withObfuscated(true);
            case "reset":
                return Style.EMPTY;
            case "color", "colour", "c":
                return parts.size() > 1 ? color(s, parts.get(1).toLowerCase()) : null;
            case "click":
                if (parts.size() < 3) {
                    return null;
                }
                String value = parts.get(2);
                try {
                    return switch (parts.get(1).toLowerCase()) {
                        case "open_url" -> s.withClickEvent(new ClickEvent.OpenUrl(URI.create(value)));
                        case "run_command" -> s.withClickEvent(new ClickEvent.RunCommand(value));
                        case "suggest_command" -> s.withClickEvent(new ClickEvent.SuggestCommand(value));
                        case "copy_to_clipboard" -> s.withClickEvent(new ClickEvent.CopyToClipboard(value));
                        default -> null;
                    };
                } catch (IllegalArgumentException e) {
                    return null;
                }
            default:
                return color(s, name);
        }
    }

    private static Style color(Style s, String name) {
        return TextColor.parseColor(name).result().map(s::withColor).orElse(null);
    }
}
