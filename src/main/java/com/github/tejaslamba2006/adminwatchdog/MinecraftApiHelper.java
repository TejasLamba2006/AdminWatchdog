package com.github.tejaslamba2006.adminwatchdog;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Item display metadata for creative-inventory embeds and log lines.
 * Stateless — everything is computed on demand from the Material.
 */
public final class MinecraftApiHelper {

    private static final String IMAGE_BASE_URL = "https://mc.nerothe.com/img/1.21.8";

    private MinecraftApiHelper() {
    }

    public static ItemData getItemData(ItemStack item) {
        return new ItemData(formatItemName(item.getType()), getImageUrl(item.getType()));
    }

    static String formatItemName(Material material) {
        return Arrays.stream(material.name().toLowerCase().split("_"))
                .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1))
                .collect(Collectors.joining(" "));
    }

    static String getImageUrl(Material material) {
        return IMAGE_BASE_URL + "/minecraft_" + material.name().toLowerCase() + ".png";
    }

    /**
     * Plain-text display name of the item, or the humanized material name if it has none.
     */
    public static String getItemDisplayName(ItemStack item) {
        String custom = getCustomName(item);
        return custom.isEmpty() ? item.getType().name().toLowerCase().replace('_', ' ') : custom;
    }

    /**
     * Plain-text custom display name, or "" if the item has none.
     */
    public static String getCustomName(ItemStack item) {
        try {
            if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) {
                return PlainTextComponentSerializer.plainText()
                        .serialize(item.getItemMeta().displayName()).trim();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public record ItemData(String name, String imageUrl) {
    }
}
