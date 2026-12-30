package com.dash.client.client;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Two isolated retail Minecraft processes. Neither fixture connects to a public server. */
final class MirrorSmoke {
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4);
    private final Path dir = Path.of(System.getProperty("dash.mirror.test"));
    private final boolean host = "host".equals(System.getProperty("dash.module.run"));
    private int phase, ticks;
    private boolean finished, jumped, moved, turned, changed;
    private double x, y, z;

    void run() { ClientTickEvents.END_CLIENT_TICK.register(this::tick); }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static void pass(String s) { System.out.println("MODULE_SMOKE PASS " + s); }
    private void advance() {
        phase++;
        ticks = 0;
        System.out.println("MODULE_SMOKE stage " + phase);
    }
    private boolean signal(String s) { return Files.isRegularFile(dir.resolve(s)); }
    private void send(String s) throws Exception { Files.writeString(dir.resolve(s), "OK"); }
    private static void picture(Minecraft mc, String s) {
        Screenshot.grab(mc.gameDirectory, s + ".png", mc.getMainRenderTarget(), 1, msg -> {});
    }
    private void done(Minecraft mc) {
        finished = true;
        MirrorSession.stop();
        pass("ALL");
        mc.stop();
    }

    private void tick(Minecraft mc) {
        if (finished) return;
        try {
            check(System.nanoTime() < deadline && !signal("failed"), "timeout or peer failed " + phase + "/" + ticks);
            if (phase == 0) {
                if (mc.screen instanceof AccessibilityOnboardingScreen) {
                    mc.options.onboardingAccessibilityFinished();
                    mc.setScreen(new TitleScreen());
                }
                if (!(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) return;
                check(mc.gameDirectory.getCanonicalFile().equals(new File(System.getProperty("dash.module.test")).getCanonicalFile()),
                        "isolated fixture");
                mc.options.pauseOnLostFocus = false;
                mc.options.renderDistance().set(5);
                mc.options.framerateLimit().set(60);
                if (host) {
                    var rules = new GameRules(FeatureFlags.DEFAULT_FLAGS);
                    rules.set(GameRules.SPAWN_MOBS, false, null);
                    mc.createWorldOpenFlows().createFreshLevel("mirror-test",
                            new LevelSettings("LAN Test", GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules,
                                    WorldDataConfiguration.DEFAULT), new WorldOptions(1810L, false, false),
                            WorldPresets::createFlatWorldDimensions, mc.screen);
                } else {
                    var menu = new JoinMultiplayerScreen(mc.screen);
                    mc.setScreen(menu);
                    var open = menu.children().stream().filter(c -> c instanceof Button b &&
                            b.getMessage().getString().equals("Double Session")).map(Button.class::cast).findFirst().orElseThrow();
                    open.onPress(new KeyEvent(257, 0, 0));
                    click(mc, 3);
                    check(mc.screen instanceof MirrorJoinScreen, "LAN panel");
                    code(mc, "invalid");
                    check(mc.screen instanceof MirrorJoinScreen && !MirrorSession.connected(), "bad code not accepted");
                    pass("real Multiplayer screen, LAN and invalid invitation");
                }
                advance();
                return;
            }
            ticks++;
            if (host) host(mc); else viewer(mc);
        } catch (Throwable t) {
            finished = true;
            try { send("failed"); } catch (Exception ignore) {}
            System.err.println("MODULE_SMOKE failure stage " + phase + ", ticks=" + ticks + ", code=" + MirrorSession.failure());
            t.printStackTrace();
            MirrorSession.stop();
            mc.stop();
        }
    }

    private void host(Minecraft mc) throws Exception {
        if (mc.level == null || mc.player == null || mc.getOverlay() != null) return;
        check(mc.hasSingleplayerServer() && mc.getConnection().getConnection().isMemoryConnection(), "local world");
        var p = mc.player;
        if (phase == 1 && mc.screen == null && p.onGround()) {
            x = p.getX(); y = p.getY(); z = p.getZ();
            p.setYRot(0); p.setXRot(0);
            var anchor = p.blockPosition().offset(0,0,8);
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                for (int row = 0; row < 5; row++) for (int column = -3; column < 4; column++)
                    server.overworld().setBlockAndUpdate(anchor.offset(column, row, 0),
                            (column == 0 || row == 4 ? Blocks.GOLD_BLOCK : Blocks.DIAMOND_BLOCK).defaultBlockState());
            });
            mc.getConnection().sendCommand("dashmirror");
            advance();
        } else if (phase == 2 && ticks > 4) {
            check(mc.screen instanceof MirrorHostScreen, "client command opens host");
            if (ticks == 5) picture(mc, "host-panel");
            if (ticks < 12) return;
            var network = mc.screen.children().stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).findFirst().orElseThrow();
            for (int i=0; i < 128 && !network.getMessage().getString().contains("127.0.0.1"); i++) click(mc,0);
            check(network.getMessage().getString().contains("127.0.0.1"), "test only on loopback");
            click(mc,1); // Switch from the new 3D default to video.
            click(mc,2);
            check(MirrorSession.hosting() && !MirrorSession.sendingScene(), "video host button");
            mc.screen.onClose();
            advance();
        } else if (phase == 3 && MirrorSession.invitation() != null) {
            Files.writeString(dir.resolve("temp"), MirrorSession.invitation());
            Files.move(dir.resolve("temp"), dir.resolve("invite"), StandardCopyOption.ATOMIC_MOVE);
            advance();
        } else if (phase == 4 && signal("watching")) {
            check(MirrorSession.connected() && !MirrorSession.granted() && MirrorSession.invitation() == null, "read-only");
            picture(mc, "host");
            pass("host connected, single-use invitation retired, game remains local");
            MirrorSession.toggleControl(mc);
            advance();
        } else if (phase == 5) {
            moved |= Math.hypot(p.getX() - x, p.getZ() - z) > .55;
            jumped |= p.getY() - y > .25;
            turned |= Math.abs(p.getYRot()) > .2;
            changed |= p.getInventory().getSelectedSlot() == 2;
            if (ticks == 70) System.out.println("MODULE_SMOKE actions " + moved + " " + jumped + " " + turned + " " + changed);
            check(ticks < 320, "no game control");
            if (moved && jumped && turned && changed && signal("sent")) {
                pass("remote W, jump, camera and hotbar reached live host player");
                check(MirrorSession.granted(), "grant still active");
                mc.options.keyLeft.setDown(true);
                advance();
            }
        } else if (phase == 6) {
            mc.options.keyLeft.setDown(false);
            check(!MirrorSession.granted(), "local movement must reclaim control");
            send("reclaimed");
            advance();
        } else if (phase == 7 && signal("left") && !MirrorSession.hosting()) {
            check(mc.level != null && p.isAlive() && mc.getConnection().getConnection().isConnected(), "still in game");
            pass("movement priority + viewer disconnect did not disconnect player");
            done(mc);
        }
    }

    private static void click(Minecraft mc, int index) {
        mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList()
                .get(index).onPress(new KeyEvent(257,0,0));
    }
    private static void code(Minecraft mc, String s) {
        mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst()
                .orElseThrow().setValue(s);
        click(mc, 0);
    }

    private void viewer(Minecraft mc) throws Exception {
        check(mc.level == null && mc.getConnection() == null && !mc.hasSingleplayerServer(), "no duplicate login");
        if (phase == 1) {
            if (!signal("invite")) return;
            String invite = Files.readString(dir.resolve("invite"));
            Files.delete(dir.resolve("invite"));
            code(mc, invite);
            check(mc.screen instanceof MirrorViewer, "view did not open");
            advance();
            return;
        }
        if (phase == 6) {
            check(mc.screen instanceof MirrorJoinScreen && !MirrorSession.connected(), "return to menu");
            if (ticks > 8) done(mc);
            return;
        }
        var v = (MirrorViewer)mc.screen;
        check(MirrorSession.failure() == null, "viewer connection lost");
        if (phase == 2 && v.hasVideo() && ticks > 18) {
            check(!v.hasControl(), "default is view-only");
            picture(mc, "viewer");
            pass("live texture rendered without second Minecraft connection");
            send("watching");
            advance();
        } else if (phase == 3 && v.hasControl()) {
            v.keyPressed(new KeyEvent(87, 0, 0));
            v.keyPressed(new KeyEvent(32, 0, 0));
            v.keyPressed(new KeyEvent(51, 0, 0));
            advance();
        } else if (phase == 4) {
            v.mouseMoved(120 + ticks, 105);
            v.mouseMoved(124 + ticks, 105);
            if (ticks >= 10) {
                picture(mc, "viewer-control");
                v.keyReleased(new KeyEvent(32, 0, 0));
                v.keyReleased(new KeyEvent(51, 0, 0));
                send("sent");
                advance();
            }
        } else if (phase == 5 && signal("reclaimed") && !v.hasControl()) {
            v.keyPressed(new KeyEvent(256,0,0));
            send("left");
            pass("revoke control, Esc stops LAN without an extra login");
            advance();
        }
    }
}
