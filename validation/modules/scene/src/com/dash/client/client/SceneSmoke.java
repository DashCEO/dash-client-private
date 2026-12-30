package com.dash.client.client;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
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

/** Two distinct retail installations, local flat world and loopback pairing only. */
public final class SceneSmoke implements ClientModInitializer {
    @Override public void onInitializeClient() {
        String role = System.getProperty("dash.scene.role");
        Test test = switch (role) {
            case "host" -> new Host();
            case "viewer" -> new Viewer();
            default -> throw new IllegalStateException("Missing separate test directory");
        };
        ClientTickEvents.END_CLIENT_TICK.register(test::tick);
    }

    private abstract static class Test {
        final Path pair = Path.of(System.getProperty("dash.scene.test"));
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        int stage, ticks;
        boolean finished;
        boolean ready(String name) { return Files.isRegularFile(pair.resolve(name)); }
        void signal(String name) throws Exception { write(name, "OK"); }
        void write(String name, String data) throws Exception {
            Files.writeString(pair.resolve(name + ".tmp"), data);
            Files.move(pair.resolve(name + ".tmp"), pair.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        }
        static void pass(String label) { System.out.println("SCENE PASS " + label); }
        static void check(boolean ok, String reason) {
            if (!ok) throw new AssertionError(reason);
        }
        void next() {
            stage++;
            ticks = 0;
            System.out.println("SCENE stage " + stage);
        }
        void paired() { deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(100); }
        static void photo(Minecraft mc, String file) {
            Screenshot.grab(mc.gameDirectory, file + ".png", mc.getMainRenderTarget(), 1, message -> {});
        }
        void done(Minecraft mc) {
            finished = true;
            pass("ALL");
            mc.stop();
        }
        abstract void step(Minecraft mc) throws Exception;

        void tick(Minecraft mc) {
            if (finished) return;
            try {
                check(System.nanoTime() < deadline && !ready("failed"), "timeout or peer failure");
                if (stage == 0) {
                    if (mc.screen instanceof AccessibilityOnboardingScreen) {
                        mc.options.onboardingAccessibilityFinished();
                        mc.setScreen(new TitleScreen());
                    }
                    if (!(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) return;
                    String role = System.getProperty("dash.scene.role");
                    File game = pair.resolve(role).toFile().getCanonicalFile();
                    check(mc.gameDirectory.getCanonicalFile().equals(game), "unexpected game path");
                    boolean host = "host".equals(role);
                    var loader = FabricLoader.getInstance();
                    check(loader.isModLoaded("lan-companion") == host && loader.isModLoaded("dash-client") != host,
                            "wrong edition");
                    check(mc.getConnection() == null && mc.level == null, "must start disconnected");
                    mc.options.pauseOnLostFocus = false;
                    mc.options.renderDistance().set(5);
                    mc.options.framerateLimit().set(60);
                    pass("isolated " + role + " game and correct mod list");
                    next();
                }
                ticks++;
                step(mc);
            } catch (Throwable problem) {
                finished = true;
                System.err.println("SCENE failed stage=" + stage + " ticks=" + ticks);
                problem.printStackTrace();
                try { signal("failed"); } catch (Exception ignored) {}
                mc.stop();
            }
        }
    }

    private static final class Host extends Test {
        private BlockPos marker;
        private double x, y, z;
        private boolean moved, turned, jumped;

        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                var original = mc.screen;
                var menu = new JoinMultiplayerScreen(original);
                mc.setScreen(menu);
                var open = menu.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(b -> b.getMessage().equals(LanCompanion.label("open"))).findFirst().orElseThrow();
                open.onPress(new KeyEvent(257, 0, 0));
                check(mc.screen instanceof LanPairScreen, "pairing panel did not open");
                mc.setScreen(original);
                Inet4Address loop = (Inet4Address)InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                check("example.org:25565".equals(LanCompanion.endpoint("ExamPle.org")), "server and default port");
                try {
                    LanCompanion.start(mc, loop, "bad host:65537");
                    throw new AssertionError("invalid address accepted");
                } catch (IllegalArgumentException expected) { }
                LanCompanion.start(mc, loop, "");
                pass("Multiplayer panel, address validation, pre-login invitation");
                next();
                return;
            }
            check(stage == 9 || LanCompanion.active(), "host closed " + LanCompanion.failure());
            if (stage == 2 && LanCompanion.invitation() != null) {
                write("invite", LanCompanion.invitation());
                next();
            } else if (stage == 3 && LanCompanion.paired()) {
                check(mc.level == null && mc.getConnection() == null && LanCompanion.invitation() == null,
                        "must pair before world load and retire code");
                paired();
                pass("one-use pairing before login");
                var rules = new GameRules(FeatureFlags.DEFAULT_FLAGS);
                rules.set(GameRules.SPAWN_MOBS, false, null);
                mc.createWorldOpenFlows().createFreshLevel("scene-test", new LevelSettings("Scene QA",
                        GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1810L, false, false), WorldPresets::createFlatWorldDimensions, mc.screen);
                next();
            } else if (stage >= 4 && mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null) {
                check(mc.hasSingleplayerServer() && mc.getConnection().getConnection().isMemoryConnection(), "test world");
                var p = mc.player;
                if (stage == 4 && p.onGround()) {
                    check(!LanCompanion.granted(), "view only by default");
                    x = p.getX(); y = p.getY(); z = p.getZ();
                    p.setYRot(0);
                    p.setXRot(0);
                    marker = p.blockPosition().offset(0, 1, 6);
                    var server = mc.getSingleplayerServer();
                    server.execute(() -> {
                        SceneDisplayChecks.Hotbar.seed(server.getPlayerList().getPlayer(p.getUUID()));
                        var stand = new net.minecraft.world.entity.decoration.ArmorStand(
                                server.overworld(), x, y, z + 2.5);
                        stand.setNoGravity(true);
                        server.overworld().addFreshEntity(stand);
                        for (int i = -2; i <= 2; i++) for (int j = -1; j <= 2; j++)
                            server.overworld().setBlockAndUpdate(marker.offset(i,j,0),
                                    (i == 0 ? Blocks.GOLD_BLOCK : Blocks.DIAMOND_BLOCK).defaultBlockState());
                    });
                    write("marker", marker.getX() + " " + marker.getY() + " " + marker.getZ());
                    next();
                } else if (stage == 5 && ready("seen")) {
                    photo(mc, "host-3d");
                    var server = mc.getSingleplayerServer();
                    server.execute(() -> server.overworld().setBlockAndUpdate(marker, Blocks.EMERALD_BLOCK.defaultBlockState()));
                    next();
                } else if (stage == 6 && ready("updated")) {
                    LanCompanion.toggleControl(mc);
                    check(LanCompanion.granted(), "F8 handoff");
                    next();
                } else if (stage == 7) {
                    moved |= Math.hypot(p.getX()-x, p.getZ()-z) > .35;
                    jumped |= p.getY() - y > .2;
                    turned |= Math.abs(p.getYRot()) > .2;
                    if (ticks % 100 == 0)
                        System.out.println("SCENE moved=" + moved + " jumped=" + jumped + " turned=" + turned + " grant=" + LanCompanion.granted());
                    if (moved && jumped && turned && ready("sent")) {
                        check(LanCompanion.granted(), "control unexpectedly revoked");
                        check(p.getInventory().getSelectedSlot() == 4, "selected slot not applied on PC 2");
                        pass("explicit F8, movement, jump and yaw");
                        mc.options.keyLeft.setDown(true);
                        next();
                    }
                } else if (stage == 8) {
                    mc.options.keyLeft.setDown(false);
                    check(!LanCompanion.granted(), "local control did not take precedence");
                    signal("reclaimed");
                    next();
                } else if (stage == 9 && ready("left") && !LanCompanion.active()) {
                    check(p.isAlive() && mc.getConnection().getConnection().isConnected(), "host disconnected");
                    pass("local priority and guest departure leave the game intact");
                    done(mc);
                }
            }
        }
    }

    private static final class Viewer extends Test {
        private BlockPos marker;
        private int seenTicks;
        private final SceneDisplayChecks display = new SceneDisplayChecks();
        private boolean checkingDisplay;
        private double x, z;

        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                if (!ready("invite")) return;
                String invite = Files.readString(pair.resolve("invite"));
                Files.delete(pair.resolve("invite"));
                MirrorSession.join(mc, invite, new MirrorViewer(mc.screen));
                next();
                return;
            }
            if (stage == 7) {
                if (ticks < 15) return;
                check(!MirrorSession.connected() && mc.level == null && mc.player == null && mc.getConnection() == null,
                        "scene teardown must release the local level");
                pass("Esc leaves scene, no residual login or player");
                done(mc);
                return;
            }
            check(MirrorSession.failure() == null, "viewer closed " + MirrorSession.failure());
            if (checkingDisplay) {
                if (!display.finished(mc)) return;
                checkingDisplay = false;
                pass("9 hotbar slots, stripped names, crosshair, C zoom, Right Shift, Midnight and Esc");
                signal("seen");
                next();
                return;
            }
            if (stage == 5 && !display.controlMenuClosed(mc)) return;
            check(mc.screen instanceof MirrorViewer, "viewer closed early");
            check(!mc.hasSingleplayerServer() && mc.getCurrentServer() == null, "unexpected server login");
            var view = (MirrorViewer)mc.screen;
            if (stage == 2 && MirrorSession.connected()) {
                paired();
                next();
            }
            if (mc.player == null || mc.level == null || !ready("marker")) return;
            if (marker == null) {
                var pos = Files.readString(pair.resolve("marker")).split(" ");
                marker = new BlockPos(Integer.parseInt(pos[0]), Integer.parseInt(pos[1]), Integer.parseInt(pos[2]));
            }
            if (stage == 3 && mc.level.getBlockState(marker).is(Blocks.GOLD_BLOCK) && ++seenTicks > 45) {
                check(!view.hasControl(), "must start in view mode");
                check(mc.level.getEntitiesOfClass(net.minecraft.world.entity.decoration.ArmorStand.class,
                        mc.player.getBoundingBox().inflate(10)).size() == 1, "one visible actor");
                var camera = mc.options.getCameraType();
                view.keyPressed(new KeyEvent(294, 0, 0));
                check(camera != mc.options.getCameraType(), "local perspective");
                pass("visible actor and independent camera mode");
                photo(mc, "viewer-3d");
                pass("native ClientLevel with gold marker and no server login");
                checkingDisplay = true;
            } else if (stage == 4 && mc.level.getBlockState(marker).is(Blocks.EMERALD_BLOCK)) {
                x = mc.player.getX(); z = mc.player.getZ();
                pass("changed block updated in native ClientLevel");
                signal("updated");
                next();
            } else if (stage == 5 && view.hasControl()) {
                pass("dashboard holds neutral input and returns to manual control");
                view.keyPressed(new KeyEvent(53, 0, 0));
                view.keyReleased(new KeyEvent(53, 0, 0));
                view.keyPressed(new KeyEvent(87, 0, 0));
                view.keyPressed(new KeyEvent(32, 0, 0));
                next();
            } else if (stage == 6) {
                if (ticks <= 12) {
                    view.mouseMoved(120 + ticks, 100);
                    view.mouseMoved(124 + ticks, 100);
                }
                if (ticks == 12) {
                    view.keyReleased(new KeyEvent(87, 0, 0));
                    view.keyReleased(new KeyEvent(32, 0, 0));
                }
                if (ticks >= 12 && !ready("sent") && Math.hypot(mc.player.getX()-x, mc.player.getZ()-z) > .2) {
                    if (mc.player.getInventory().getSelectedSlot() != 4 || !SceneDisplayChecks.Hotbar.ready(mc.player)) {
                        check(ticks < 120, "viewer hotbar selection did not synchronize");
                        return;
                    }
                    pass("F8 hotbar selection reached PC 2 and returned to PC 1");
                    photo(mc, "viewer-moved");
                    pass("motion returned to native world");
                    signal("sent");
                }
                if (ready("reclaimed") && !view.hasControl()) {
                    view.keyPressed(new KeyEvent(256, 0, 0));
                    signal("left");
                    next();
                }
            }
        }
    }
}
