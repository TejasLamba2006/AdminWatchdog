package com.github.tejaslamba2006.adminwatchdog.fabric.gametest;

import com.github.tejaslamba2006.adminwatchdog.fabric.AdminWatchdogMod;
import com.github.tejaslamba2006.adminwatchdog.fabric.service.AuditLogStorage;
import com.mojang.blaze3d.platform.InputConstants;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * Drives a real client against an in-process dedicated server running AdminWatchdog and checks that
 * gamemode, creative-inventory and creative drop/pickup events reach the audit log and the webhook.
 */
public class CreativeEventsGameTest implements FabricClientGameTest {
    private final List<String> webhookBodies = new CopyOnWriteArrayList<>();
    private final List<String> failures = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("AWTEST_EXTERNAL") != null) {
            runExternal(ctx);
            return;
        }
        HttpServer webhook = startWebhook();
        try {
            seedConfig("http://127.0.0.1:" + webhook.getAddress().getPort() + "/hook");
            Properties props = new Properties();
            props.setProperty("online-mode", "false");
            props.setProperty("gamemode", "survival");
            try (TestDedicatedServerContext server = ctx.worldBuilder().createServer(props);
                    var conn = server.connect()) {
                scenario(ctx, server, conn);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            webhook.stop(0);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("AdminWatchdog creative gametest failures:\n" + String.join("\n", failures));
        }
    }

    private void scenario(ClientGameTestContext ctx, TestDedicatedServerContext server, TestServerConnection conn) throws Exception {
        String name = ctx.computeOnClient(mc -> mc.player.getName().getString());
        System.out.println("AWTEST player=" + name);
        AuditLogStorage audit = AdminWatchdogMod.getInstance().getAuditLogStorage();
        server.runCommand("op " + name);
        ctx.waitTicks(5);

        // 1. gamemode change by a real client command (also a monitored op command)
        ctx.runOnClient(mc -> mc.player.connection.sendCommand("gamemode creative"));
        server.waitFor(s -> s.getPlayerList().getPlayers().get(0).isCreative());
        ctx.waitTicks(10);

        // 2. no-op gamemode change must not be logged again
        int before = count(audit, name, "gamemode-change");
        ctx.runOnClient(mc -> mc.player.connection.sendCommand("gamemode creative"));
        ctx.waitTicks(20);
        check(count(audit, name, "gamemode-change") == before, "re-selecting the same gamemode was logged again");

        // Opening the creative inventory and picking an item make the client re-send slots that did not change.
        server.runCommand("give " + name + " minecraft:cobblestone 64");
        server.runCommand("give " + name + " minecraft:torch 12");
        server.runCommand("give " + name + " minecraft:iron_sword");
        ctx.waitTicks(20);
        ctx.getInput().pressKey(o -> o.keyInventory);
        ctx.waitFor(mc -> mc.gui.screen() instanceof CreativeModeInventoryScreen);
        ctx.waitTicks(20);
        conn.waitForServerboundPackets();
        ctx.waitTicks(10);
        int opened = count(audit, name, "creative-inventory");
        check(opened == 0, "opening the creative inventory logged " + opened + " entries, expected 0");

        // Hover the first palette item (GUI is 195x136, first slot at 9,18) and press hotbar key 5.
        double[] cursor = ctx.computeOnClient(mc -> {
            double scale = mc.getWindow().getGuiScale();
            return new double[] {((mc.gui.screen().width - 195) / 2 + 17) * scale, ((mc.gui.screen().height - 136) / 2 + 26) * scale};
        });
        ctx.getInput().setCursorPos(cursor[0], cursor[1]);
        ctx.waitTicks(5);
        ctx.getInput().pressKey(o -> o.keyHotbarSlots[4]);
        ctx.waitTicks(20);
        conn.waitForServerboundPackets();
        ctx.waitTicks(10);
        List<String> picked = audit.getRecentEntries(name, 50).get().stream()
                .filter(e -> e.type().equals("creative-inventory")).map(AuditLogStorage.Entry::detail).toList();
        System.out.println("AWTEST picked=" + picked);
        check(picked.size() - opened == 1, "picking one item logged " + (picked.size() - opened) + " entries, expected 1");

        // Same with the mouse: click the palette item, then the 7th hotbar slot (at 117,112).
        double[] hotbar = ctx.computeOnClient(mc -> {
            double scale = mc.getWindow().getGuiScale();
            return new double[] {((mc.gui.screen().width - 195) / 2 + 125) * scale, ((mc.gui.screen().height - 136) / 2 + 120) * scale};
        });
        ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTicks(5);
        ctx.getInput().setCursorPos(hotbar[0], hotbar[1]);
        ctx.waitTicks(5);
        ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTicks(20);
        conn.waitForServerboundPackets();
        ctx.waitTicks(10);
        int clicked = count(audit, name, "creative-inventory") - picked.size();
        check(clicked == 1, "placing one item with the mouse logged " + clicked + " entries, expected 1");
        ctx.setScreen(() -> null);
        ctx.waitTicks(5);

        // 3. take from creative menu (slot 36 = first hotbar slot) -> creative-inventory
        ctx.runOnClient(mc -> mc.gameMode.handleCreativeModeItemAdd(new ItemStack(Items.DIAMOND_SWORD), 36));
        conn.waitForServerboundPackets();
        ctx.waitTicks(10);

        // 4. drop from creative menu -> creative-item-drop
        ctx.runOnClient(mc -> mc.gameMode.handleCreativeModeItemDrop(new ItemStack(Items.DIAMOND, 3)));
        conn.waitForServerboundPackets();
        ctx.waitTicks(10);

        java.util.concurrent.atomic.AtomicReference<String> pickerName = new java.util.concurrent.atomic.AtomicReference<>("");
        // 5. another player picks the dropped item up -> creative-item-pickup
        server.runOnServer(s -> {
            ServerPlayer dropper = s.getPlayerList().getPlayers().get(0);
            var level = dropper.level();
            List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(dropper.blockPosition()).inflate(8));
            ItemEntity diamonds = items.stream().filter(i -> i.getItem().is(Items.DIAMOND)).findFirst().orElse(null);
            check(diamonds != null, "dropped diamonds entity not found on the server");
            if (diamonds != null) {
                FakePlayer picker = FakePlayer.get(level);
                pickerName.set(picker.getPlainTextName());
                diamonds.setNoPickUpDelay();
                diamonds.playerTouch(picker);
            }
        });
        ctx.waitTicks(10);

        // 6. a creative drop by thrown stack mid-air by dropper picking own item must not be a cross-player pickup
        ctx.waitTicks(40); // let batching/executors flush
        List<AuditLogStorage.Entry> all = audit.getRecentEntries(name, 50).get();
        System.out.println("AWTEST entries=" + all.stream().map(e -> e.type() + ":" + e.detail()).collect(Collectors.joining(" || ")));
        check(count(all, "gamemode-change") == 1, "expected exactly 1 gamemode-change, got " + count(all, "gamemode-change"));
        check(count(all, "creative-inventory") == 4, "expected 4 creative-inventory entries (key pick + mouse pick + take + drop), got " + count(all, "creative-inventory"));
        check(all.stream().noneMatch(e -> e.detail().contains("Message not found")), "an audit entry used a missing message key");
        check(count(all, "creative-item-drop") == 1, "expected 1 creative-item-drop, got " + count(all, "creative-item-drop"));
        List<AuditLogStorage.Entry> pick = audit.getRecentEntries(pickerName.get(), 50).get();
        check(count(pick, "creative-item-pickup") == 1, "expected 1 creative-item-pickup by the fake picker, got " + count(pick, "creative-item-pickup"));

        String hooks = String.join("\n", webhookBodies);
        System.out.println("AWTEST webhook=" + hooks.replace('\n', ' '));
        check(!webhookBodies.isEmpty(), "webhook received nothing");
        check(!hooks.contains("Message not found"), "webhook carried a missing message key");
        check(hooks.contains("switched gamemode"), "webhook never carried the gamemode change");
        check(hooks.toLowerCase().contains("diamond"), "webhook never mentioned the diamond drop");
        check(hooks.toLowerCase().contains("sword"), "webhook never mentioned the creative sword");

        String text = readLogs(Path.of("config/adminwatchdog"));
        System.out.println("AWTEST commands.log=" + text.replace('\n', '|'));
        check(text.contains(name), "commands.log has no entries for " + name);
        Path rotated = Path.of("config/adminwatchdog/commands.log.1");
        check(Files.exists(rotated) && Files.readString(rotated).startsWith(OLD_LOG), "the full commands.log was not moved to commands.log.1");
        check(!text.contains(OLD_LOG), "commands.log still has the entries from before rotation");
    }

    private static String readLogs(Path dir) throws java.io.IOException {
        try (var files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().matches("commands.*\\.log")).map(p -> {
                try {
                    return Files.readString(p);
                } catch (Exception e) {
                    return "";
                }
            }).collect(Collectors.joining("\n"));
        }
    }

    /**
     * Same real-client actions against an already running server (e.g. the Paper plugin).
     * AWTEST_EXTERNAL=host:port, AWTEST_HOOK_PORT=port the server's webhook-url points at,
     * AWTEST_LOGDIR=directory holding the plugin's commands*.log files. Player must be op ("Player0").
     */
    private void runExternal(ClientGameTestContext ctx) {
        String address = System.getenv("AWTEST_EXTERNAL");
        int hookPort = Integer.parseInt(System.getenv("AWTEST_HOOK_PORT"));
        Path logDir = Path.of(System.getenv("AWTEST_LOGDIR"));
        HttpServer webhook;
        try {
            webhook = HttpServer.create(new InetSocketAddress("127.0.0.1", hookPort), 0);
            webhook.createContext("/", ex -> {
                webhookBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                ex.sendResponseHeaders(204, -1);
                ex.close();
            });
            webhook.start();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        try {
            ctx.runOnClient(mc -> net.minecraft.client.gui.screens.ConnectScreen.startConnecting(
                    new net.minecraft.client.gui.screens.TitleScreen(), mc,
                    net.minecraft.client.multiplayer.resolver.ServerAddress.parseString(address),
                    new net.minecraft.client.multiplayer.ServerData("awtest", address,
                            net.minecraft.client.multiplayer.ServerData.Type.OTHER),
                    false, null));
            ctx.waitFor(mc -> mc.player != null && mc.level != null, 20 * 90);
            ctx.waitTicks(40);

            ctx.runOnClient(mc -> mc.player.connection.sendCommand("gamemode creative"));
            ctx.waitFor(mc -> mc.player.hasInfiniteMaterials(), 20 * 20);
            for (String item : List.of("cobblestone 64", "torch 12", "iron_sword")) {
                ctx.runOnClient(mc -> mc.player.connection.sendCommand("give @s minecraft:" + item));
            }
            ctx.waitFor(mc -> mc.player.getInventory().contains(new ItemStack(Items.IRON_SWORD)), 20 * 20);
            ctx.getInput().pressKey(o -> o.keyInventory);
            ctx.waitFor(mc -> mc.gui.screen() instanceof CreativeModeInventoryScreen);
            ctx.waitTicks(60);
            int opened = count(readLogs(logDir), "(creative)");
            check(opened == 0, "opening the creative inventory logged " + opened + " entries, expected 0");
            ctx.setScreen(() -> null);
            ctx.waitTicks(5);
            ctx.runOnClient(mc -> mc.gameMode.handleCreativeModeItemAdd(new ItemStack(Items.DIAMOND_SWORD), 36));
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> mc.gameMode.handleCreativeModeItemDrop(new ItemStack(Items.DIAMOND, 3)));
            ctx.waitTicks(60);

            String text = readLogs(logDir);
            String hooks = String.join("\n", webhookBodies);
            System.out.println("AWTEST ext.log=" + text.replace('\n', '|'));
            System.out.println("AWTEST ext.webhook=" + hooks.replace('\n', ' '));
            check(!text.contains("Message not found") && !hooks.contains("Message not found"), "a missing message key was emitted");
            check(count(text, "switched gamemode") == 1, "expected 1 gamemode-change log line, got " + count(text, "switched gamemode"));
            check(count(text.toLowerCase(), "diamond sword") == 1, "expected 1 log line for the creative sword, got " + count(text.toLowerCase(), "diamond sword"));
            check(count(text.toLowerCase(), "dropped 3x diamond") >= 1, "no log line for the dropped diamonds");
            check(hooks.contains("switched gamemode"), "webhook never carried the gamemode change");
            check(hooks.toLowerCase().contains("sword"), "webhook never carried the creative sword");
            check(hooks.toLowerCase().contains("diamond"), "webhook never carried the diamond drop");
            ctx.runOnClient(mc -> mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("awtest done")));
            ctx.waitFor(mc -> mc.level == null, 20 * 20);
            ctx.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            webhook.stop(0);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("AdminWatchdog external gametest failures:\n" + String.join("\n", failures));
        }
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length())) {
            n++;
        }
        return n;
    }

    private int count(AuditLogStorage audit, String player, String type) throws Exception {
        return count(audit.getRecentEntries(player, 50).get(), type);
    }

    private static int count(List<AuditLogStorage.Entry> entries, String type) {
        return (int) entries.stream().filter(e -> e.type().equals(type)).count();
    }

    private void check(boolean ok, String message) {
        if (!ok) {
            System.out.println("AWTEST FAIL " + message);
            failures.add(" - " + message);
        }
    }

    private HttpServer startWebhook() {
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            http.createContext("/", ex -> {
                webhookBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                ex.sendResponseHeaders(204, -1);
                ex.close();
            });
            http.start();
            return http;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static final String OLD_LOG = "entry from before rotation";

    /** Default config with the webhook and drop tracking pointed at the test setup, plus a commands.log that is already full. */
    private static void seedConfig(String url) throws Exception {
        String yml;
        try (var in = CreativeEventsGameTest.class.getResourceAsStream("/config.yml")) {
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        yml = yml.replace("webhook-url: \"\"", "webhook-url: \"" + url + "\"")
                .replace("max-file-size: 10", "max-file-size: 1")
                .replaceFirst("batching:\\n    enabled: true", "batching:\n    enabled: false")
                .replaceFirst("creative-item-drops:\\n    enabled: false", "creative-item-drops:\n    enabled: true")
                .replaceFirst("update-checker:\\n  # Enable automatic update checking\\n  enabled: true",
                        "update-checker:\n  # Enable automatic update checking\n  enabled: false");
        Path dir = Path.of("config/adminwatchdog");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("config.yml"), yml);
        Files.writeString(dir.resolve("commands.log"), OLD_LOG + "\n" + "x".repeat(1024 * 1024) + "\n");
    }
}
