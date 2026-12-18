package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Item display metadata for creative-inventory embeds and log lines.
 * Stateless — everything is computed on demand from the ItemStack.
 */
public final class MinecraftApiHelper {

    private static final String IMAGE_BASE_URL = "https://mc.nerothe.com/img/1.21.8";

    private MinecraftApiHelper() {
    }

    public static ItemData getItemData(ItemStack item) {
        String path = itemPath(item);
        return new ItemData(formatItemName(path), IMAGE_BASE_URL + "/minecraft_" + path + ".png");
    }

    /** Registry path of the item, e.g. "diamond_sword". */
    public static String itemPath(ItemStack item) {
        return BuiltInRegistries.ITEM.getKey(item.getItem()).getPath();
    }

    /** Upper-case registry path, the Fabric stand-in for Bukkit's Material name. */
    public static String materialName(ItemStack item) {
        return itemPath(item).toUpperCase();
    }

    static String formatItemName(String path) {
        return Arrays.stream(path.split("_"))
                .filter(word -> !word.isEmpty())
                .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1))
                .collect(Collectors.joining(" "));
    }

    /** Plain-text display name of the item (custom name if set, else the default item name). */
    public static String getItemDisplayName(ItemStack item) {
        return item.getHoverName().getString().trim();
    }

    /** Plain-text custom display name, or "" if the item has none. */
    public static String getCustomName(ItemStack item) {
        Component custom = item.get(DataComponents.CUSTOM_NAME);
        return custom == null ? "" : custom.getString().trim();
    }

    /** "Sharpness 5, Unbreaking 3", or "" if none. */
    public static String getEnchantments(ItemStack item) {
        ItemEnchantments enchants = item.get(DataComponents.ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) {
            return "";
        }
        return enchants.entrySet().stream()
                .map(entry -> {
                    String name = entry.getKey().unwrapKey()
                            .map(key -> key.identifier().getPath().replace('_', ' '))
                            .orElse("unknown enchantment");
                    return Character.toUpperCase(name.charAt(0)) + name.substring(1) + " " + entry.getIntValue();
                })
                .collect(Collectors.joining(", "));
    }

    /** Non-empty plain-text lore lines. */
    public static List<String> getLore(ItemStack item) {
        ItemLore lore = item.get(DataComponents.LORE);
        if (lore == null) {
            return List.of();
        }
        return lore.lines().stream().map(line -> line.getString().trim()).filter(line -> !line.isEmpty()).toList();
    }

    public record ItemData(String name, String imageUrl) {
    }
}
