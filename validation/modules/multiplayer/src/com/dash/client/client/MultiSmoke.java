package com.dash.client.client;

import java.io.File;
import java.net.ServerSocket;
import java.net.InetSocketAddress;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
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
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.Level;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import dashmodulesmoke.mixin.KeyboardInvoker;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Two distinct retail installations, local flat world and loopback pairing only. */
public final class MultiSmoke implements ClientModInitializer {
    private static final boolean REVERSE = Boolean.getBoolean("dash.scene.reverse");
    private static final String TRAVEL = System.getProperty("dash.scene.travel", "full");
    private static final boolean CUSTOM = TRAVEL.equals("full") || TRAVEL.equals("custom") || TRAVEL.equals("late");
    private static final boolean RECONFIG = TRAVEL.equals("full") || TRAVEL.equals("reconfig");
    private static final boolean LATE = TRAVEL.equals("late");
    private static final Identifier ARENA = Identifier.fromNamespaceAndPath("qa", "arena");
    @Override public void onInitializeClient() {
        String role = System.getProperty("dash.scene.role");
        Test test = switch (role) {
            case "host" -> REVERSE ? new DashHost() : new Host();
            case "server" -> new Server();
            case "viewer" -> REVERSE ? new CompanionViewer() : new Viewer();
            default -> throw new IllegalStateException("Missing separate test directory");
        };
        ClientTickEvents.END_CLIENT_TICK.register(test::tick);
    }

    private abstract static class Test {
        final Path pair = Path.of(System.getProperty("dash.scene.test"));
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        int stage, ticks;
        boolean finished;
        private int travel, stable;
        private boolean grantedForHop;
        private net.minecraft.client.multiplayer.ClientLevel previous;
        boolean arrived(Minecraft mc, boolean hasControl, boolean rendered) throws Exception {
            if (travel == 0) {
                if (!mc.level.getBlockState(Server.MARKER).is(Blocks.EMERALD_BLOCK)) return false;
                previous = mc.level;
                if (TRAVEL.equals("full")) {
                    if (!ready("hold-before-hop")) signal("hold-before-hop");
                    if (!hasControl) return false;
                    mc.screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_LEFT_SHIFT, 0, GLFW.GLFW_MOD_SHIFT));
                    travel = 1;
                    return false;
                }
                signal("travel-start");
                travel = CUSTOM && !LATE ? 1 : 3;
            }
            if (travel == 1) {
                if (!rendered || !mc.level.getBlockState(Server.MARKER).is(Blocks.REDSTONE_BLOCK)
                        || !SceneDisplayChecks.Hotbar.ready(mc.player) || ++stable < 30) return false;
                check(!hasControl && !mc.player.isCrouching(), "old controls retained in new world");
                mc.screen.keyReleased(new KeyEvent(GLFW.GLFW_KEY_LEFT_SHIFT, 0, 0));
                check(previous != mc.level, "stale hub scene in custom world");
                check(mc.level.getBlockState(Server.MARKER.east()).isAir(), "stale hub terrain");
                check(mc.level.getEntitiesOfClass(net.minecraft.world.entity.decoration.ArmorStand.class,
                        mc.player.getBoundingBox().inflate(10)).isEmpty(), "stale hub actor");
                pass("custom arena terrain, no stale player or blocks, hotbar refreshed");
                photo(mc, "custom-arena");
                previous = mc.level;
                signal("arena-seen");
                travel = 2;
                stable = 0;
            }
            if (travel == 2) {
                if (!rendered || !mc.level.getBlockState(Server.MARKER).is(Blocks.EMERALD_BLOCK)
                        || !SceneDisplayChecks.Hotbar.ready(mc.player) || ++stable < 15) return false;
                check(previous != mc.level, "stale scene after returning to hub");
                previous = mc.level;
                pass("back to hub without new code");
                signal("hub-seen");
                travel = 3;
                stable = 0;
            }
            if (RECONFIG) {
                if (!rendered || !mc.level.getBlockState(Server.MARKER.above()).is(Blocks.LAPIS_BLOCK)
                        || !SceneDisplayChecks.Hotbar.ready(mc.player) || ++stable < 20) return false;
                check(previous != mc.level, "old level retained after reconfigure");
                pass("new play session rendered on existing LAN link");
                photo(mc, "after-reconfigure");
            }
            check(!hasControl, "no automatic control after travelling");
            return true;
        }
        void beforeHop(Minecraft mc, boolean granted) throws Exception {
            if (!TRAVEL.equals("full") || !ready("hold-before-hop") || ready("travel-start")) return;
            if (!grantedForHop) {
                check(!granted, "must be read-only until first F8");
                key(mc, GLFW.GLFW_KEY_F8);
                grantedForHop = true;
            } else if (granted && mc.player.isShiftKeyDown()) {
                pass("remote Shift held on host during transition");
                signal("travel-start");
            }
        }
        boolean readyForControl(Minecraft mc) {
            if (mc.screen != null || mc.getOverlay() != null || mc.level == null || mc.player == null) return false;
            return mc.player.onGround() && mc.level.getBlockState(Server.MARKER).is(Blocks.EMERALD_BLOCK);
        }
        static void key(Minecraft mc, int code) {
            var keyboard = (KeyboardInvoker)(Object)mc.keyboardHandler;
            var event = new KeyEvent(code, 0, 0);
            keyboard.localKey(mc.getWindow().handle(), GLFW.GLFW_PRESS, event);
            keyboard.localKey(mc.getWindow().handle(), GLFW.GLFW_REPEAT, event);
            keyboard.localKey(mc.getWindow().handle(), GLFW.GLFW_RELEASE, event);
        }
        static void f8(Minecraft mc, java.util.function.BooleanSupplier granted) {
            check(!granted.getAsBoolean(), "unexpected automatic handoff");
            mc.options.toggleSprint().set(true);
            if (!mc.options.keySprint.isDown()) mc.options.keySprint.setDown(true);
            mc.options.keySprint.setDown(false);
            check(mc.options.keySprint.isDown(), "fixture must retain toggle sprint");
            key(mc, GLFW.GLFW_KEY_F8);
            check(granted.getAsBoolean(), "short F8 press with toggled sprint");
            key(mc, GLFW.GLFW_KEY_F8);
            check(!granted.getAsBoolean(), "F8 reclaim");
            key(mc, GLFW.GLFW_KEY_F8);
            check(granted.getAsBoolean(), "F8 second grant");
            pass("real keyboard callback: short F8 press, repeat ignored, revoke, regrant with sprint latched");
        }
        boolean ready(String name) { return Files.isRegularFile(pair.resolve(name)); }
        void signal(String name) throws Exception { write(name, "OK"); }
        void write(String name, String data) throws Exception {
            Files.writeString(pair.resolve(name + ".tmp"), data);
            Files.move(pair.resolve(name + ".tmp"), pair.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        }
        static void pass(String label) { System.out.println("MULTI PASS " + label); }
        static void check(boolean ok, String reason) {
            if (!ok) throw new AssertionError(reason);
        }
        void next() {
            stage++;
            ticks = 0;
            System.out.println("MULTI stage " + stage);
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
                    boolean companion = (REVERSE ? "viewer" : "host").equals(role);
                    boolean dash = (REVERSE ? "host" : "viewer").equals(role);
                    var loader = FabricLoader.getInstance();
                    check(loader.isModLoaded("lan-companion") == companion && loader.isModLoaded("dash-client") == dash,
                            "wrong edition");
                    check(!loader.isModLoaded("dash-visuals"), "unexpected third edition");
                    check(dash == Files.exists(game.toPath().resolve("mods/dash-client.jar")), "unexpected Dash JAR");
                    check(mc.getConnection() == null && mc.level == null, "must start disconnected");
                    mc.options.pauseOnLostFocus = false;
                    mc.options.renderDistance().set(5);
                    mc.options.framerateLimit().set(60);
                    pass("isolated " + role + " game " + (companion ? "Companion only, no Dash" : dash ? "DashClient" : "server"));
                    next();
                }
                ticks++;
                step(mc);
            } catch (Throwable problem) {
                finished = true;
                System.err.println("MULTI failed stage=" + stage + " ticks=" + ticks);
                problem.printStackTrace();
                try { signal("failed"); } catch (Exception ignored) {}
                mc.stop();
            }
        }
    }

    private static final class Server extends Test {
        private static final BlockPos MARKER = new BlockPos(-11, -59, 6);
        private int hop;
        private long returnAt;
        private Connection guest;
        private static WorldDimensions dimensions(net.minecraft.core.HolderLookup.Provider registries) {
            var flat = WorldPresets.createFlatWorldDimensions(registries);
            if (!CUSTOM) return flat;
            var map = new java.util.LinkedHashMap<>(flat.dimensions());
            var main = map.get(LevelStem.OVERWORLD);
            map.put(ResourceKey.create(Registries.LEVEL_STEM, ARENA),
                    new LevelStem(main.type(), new FlatLevelSource(((FlatLevelSource) main.generator()).settings())));
            return new WorldDimensions(map);
        }
        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                var rules = new GameRules(FeatureFlags.DEFAULT_FLAGS);
                rules.set(GameRules.SPAWN_MOBS, false, null);
                mc.createWorldOpenFlows().createFreshLevel("local-only", new LevelSettings("Loopback",
                        GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1810L, false, false), Server::dimensions, mc.screen);
                next();
                return;
            }
            if (mc.level == null || mc.player == null || mc.screen != null || mc.getOverlay() != null) return;
            var server = mc.getSingleplayerServer();
            check(server != null && !server.isPublished() && mc.getConnection().getConnection().isMemoryConnection(), "no LAN publishing");
            check(server.getPlayerCount() <= 2, "unexpected additional guest");
            if (stage == 2 && mc.player.onGround()) {
                InetAddress loop = InetAddress.getByAddress(new byte[] {127,0,0,1});
                int port;
                try (var probe = new ServerSocket(0, 1, loop)) { port = probe.getLocalPort(); }
                server.submit(() -> {
                    server.setUsesAuthentication(false);
                    try { server.getConnection().startTcpServerListener(loop, port); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                    return true;
                }).get(10, TimeUnit.SECONDS);
                write("port", Integer.toString(port));
                pass("isolated TCP server on 127.0.0.1 only");
                next();
            } else if (stage == 3 && server.getPlayerCount() == 2) {
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    check(player != null, "real guest not found");
                    var start = LATE ? server.getLevel(ResourceKey.create(Registries.DIMENSION, ARENA)) : server.overworld();
                    player.teleportTo(start, -10.5, -60, .5, java.util.Set.of(), 0, 0, false);
                    SceneDisplayChecks.Hotbar.seed(player);
                    var stand = new net.minecraft.world.entity.decoration.ArmorStand(
                            start, player.getX(), player.getY(), player.getZ() + 2.5);
                    stand.setNoGravity(true);
                    start.addFreshEntity(stand);
                    for (int i=-2; i<=2; i++) for (int j=-1; j<=2; j++)
                        start.setBlockAndUpdate(MARKER.offset(i,j,0),
                                (i == 0 ? Blocks.GOLD_BLOCK : Blocks.DIAMOND_BLOCK).defaultBlockState());
                    return true;
                }).get(10, TimeUnit.SECONDS);
                write("marker", "-11 -59 6");
                pass("exactly one TCP guest joined the local game");
                next();
            } else if (stage == 4 && ready("seen")) {
                server.submit(() -> {
                    var start = LATE ? server.getLevel(ResourceKey.create(Registries.DIMENSION, ARENA)) : server.overworld();
                    start.setBlockAndUpdate(MARKER, Blocks.EMERALD_BLOCK.defaultBlockState());
                    return true;
                }).get(10, TimeUnit.SECONDS);
                next();
            } else if (stage == 5 && hop == 0 && ready("travel-start") && CUSTOM && !LATE) {
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    var world = server.getLevel(ResourceKey.create(Registries.DIMENSION, ARENA));
                    check(world != null, "missing custom server dimension");
                    player.teleportTo(world, -10.5, -60, .5, java.util.Set.of(), 0, 0, false);
                    world.setBlockAndUpdate(MARKER, Blocks.REDSTONE_BLOCK.defaultBlockState());
                    for (int side : new int[]{-3, 3}) for (int height = -1; height < 3; height++)
                        world.setBlockAndUpdate(MARKER.offset(side,height,0), Blocks.REDSTONE_BLOCK.defaultBlockState());
                    return true;
                }).get(10, TimeUnit.SECONDS);
                pass("hub to custom arena, same coordinates and overworld type");
                hop = 1;
            } else if (stage == 5 && hop == 1 && ready("arena-seen")) {
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    player.teleportTo(server.overworld(), -10.5, -60, .5, java.util.Set.of(), 0, 0, false);
                    return true;
                }).get(10, TimeUnit.SECONDS);
                hop = 2;
            } else if (stage == 5 && hop < 3 && RECONFIG && ready(CUSTOM ? "hub-seen" : "travel-start")) {
                guest = server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    var connection = server.getConnection().getConnections().stream()
                            .filter(c -> c.getPacketListener() == player.connection).findFirst().orElseThrow();
                    player.connection.switchToConfig();
                    return connection;
                }).get(10, TimeUnit.SECONDS);
                pass("started vanilla reconfiguration");
                hop = 3;
            } else if (stage == 5 && hop == 3 && guest.getPacketListener() instanceof ServerConfigurationPacketListenerImpl config) {
                if (Boolean.getBoolean("dash.scene.slow")) {
                    if (returnAt == 0) returnAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
                    if (System.nanoTime() < returnAt) return;
                    pass("12 seconds without a player during reconfiguration");
                }
                server.submit(() -> { config.returnToWorld(); return true; }).get(10, TimeUnit.SECONDS);
                hop = 4;
            } else if (stage == 5 && hop == 4 && server.getPlayerCount() == 2) {
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    check(guest.getPacketListener() == player.connection, "reconfiguration must retain TCP connection");
                    player.teleportTo(server.overworld(), -10.5, -60, .5, java.util.Set.of(), 0, 0, false);
                    SceneDisplayChecks.Hotbar.seed(player);
                    server.overworld().setBlockAndUpdate(MARKER.above(), Blocks.LAPIS_BLOCK.defaultBlockState());
                    return true;
                }).get(10, TimeUnit.SECONDS);
                pass("new play listener, identical server connection");
                hop = 5;
            } else if (stage == 5 && ready("left") && ready("host-still-here")) {
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayerByName("LocalSceneQA");
                    check(player != null && player.getZ() > .7 && Math.abs(player.getYRot()) > .15, "motion must reach server");
                    return true;
                }).get(10, TimeUnit.SECONDS);
                pass("server observed guest motion and yaw and retained connection after viewer quit");
                signal("ack");
                next();
            } else if (stage == 6 && server.getPlayerCount() == 1) done(mc);
        }
    }

    /** Only Dash logs into the loopback server. This test uses no public endpoints. */
    private static final class DashHost extends Test {
        private String address;
        private int guiTicks;
        private double x, y, z;
        private boolean moved, jumped, turned;
        private net.minecraft.client.multiplayer.ClientPacketListener original;
        private boolean opened, wasWatermark;
        private int checks;
        private DashClientClient.DashboardModule night, watermark;

        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                if (!ready("port")) return;
                int port = Integer.parseInt(Files.readString(pair.resolve("port")));
                check(port > 0 && port < 65536, "invalid local port");
                address = "127.0.0.1:" + port;
                DoubleSession.save(new DoubleSession.Selection(address, true));
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
                        new ServerData("Loopback", address, ServerData.Type.OTHER), false, null);
                next();
                return;
            }
            if (stage == 2) {
                if (mc.level == null || mc.player == null || mc.screen != null || mc.getOverlay() != null
                        || !mc.player.onGround() || !ready("marker") || Math.abs(mc.player.getX()+10.5) > .2) return;
                original = mc.getConnection();
                check(!mc.hasSingleplayerServer() && original != null && !original.getConnection().isMemoryConnection()
                        && original.getConnection().getRemoteAddress() instanceof InetSocketAddress remote
                        && remote.getAddress().isLoopbackAddress() && mc.getCurrentServer().ip.equals(address),
                        "Dash host TCP connection must be loopback");
                check(MirrorSession.eligible(mc) && !MirrorSession.viewingScene(), "host must qualify");
                original.sendCommand("dashmirror");
                pass("Dash on PC 1 joined loopback before creating scene invitation");
                next();
                return;
            }
            check(original.getConnection().isConnected(), "lost original TCP login");
            if (stage == 8 && RECONFIG && mc.getConnection() == null) {
                check(MirrorSession.hosting() && !MirrorSession.granted(), "lost pairing during reconfiguration");
                return;
            }
            check(mc.getConnection() != null && mc.getConnection().getConnection() == original.getConnection(),
                    "different server connection");
            if (stage == 3 && !opened) {
                check(ticks < 80, "the /dashmirror screen did not open");
                if (!(mc.screen instanceof MirrorHostScreen panel)) return;
                var buttons = panel.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
                Button network = buttons.getFirst();
                var enter = new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0);
                for (int i = 0; i < 64 && !network.getMessage().getString().contains("127.0.0.1 "); ++i) {
                    check(network.active, "test must offer localhost");
                    network.onPress(enter);
                }
                check(network.getMessage().getString().contains("127.0.0.1 "), "never host on a public or LAN interface");
                var create = buttons.stream().filter(b -> b.getMessage().getString().contains("3D")
                        && !b.getMessage().getString().startsWith("3D")).findFirst().orElseThrow();
                check(create.active, "3D button must be available");
                create.onPress(enter);
                check(MirrorSession.sendingScene(), "3D mode was not activated");
                opened = true;
                pass("PC 1 /dashmirror, 3D button, loopback selection");
            }
            check(stage >= 10 || MirrorSession.hosting(), "host stopped " + MirrorSession.failure());
            if (stage == 8) beforeHop(mc, MirrorSession.granted());
            if (stage == 3 && MirrorSession.invitation() != null) {
                write("invite", MirrorSession.invitation());
                mc.screen.onClose();
                next();
            } else if (stage == 4 && MirrorSession.connected()) {
                check(MirrorSession.invitation() == null && !MirrorSession.granted(), "one use, viewer only");
                paired();
                next();
            } else if (stage == 5 && ready("seen")) {
                KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_RIGHT_SHIFT));
                next();
            } else if (stage == 6 && mc.screen instanceof DashDashboardScreen dashboard) {
                if (++guiTicks < 10) return;
                var modules = DashClientClient.dashboardModules();
                check(dashboard.visibleModules() == modules.size(), "not all ordinary modules are listed");
                var ids = modules.stream().map(DashClientClient.DashboardModule::id).toList();
                check(ids.containsAll(java.util.List.of("Atmosphere", "Trigger Bot", "KillAura (Crits)", "Auto Warden", "No Slow")),
                      "incomplete module categories");
                night = modules.stream().filter(m -> m.id().equals("Night Vision")).findFirst().orElseThrow();
                watermark = modules.stream().filter(m -> m.id().equals("Watermark")).findFirst().orElseThrow();
                check(!night.enabled().getAsBoolean() && !mc.player.hasEffect(MobEffects.NIGHT_VISION), "unexpected QA effect");
                wasWatermark = watermark.enabled().getAsBoolean();
                pass("PC 1 Right Shift opened full ClickGUI, " + modules.size() + " modules");
                photo(mc, "host-dashboard");
                dashboard.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                next();
            } else if (stage == 7 && mc.screen == null && mc.getOverlay() == null) {
                check(MirrorSession.connected() && !MirrorSession.granted(), "closing host menu dropped link or granted control");
                ++checks;
                if (checks == 1) {
                    night.toggle().run();
                    watermark.toggle().run();
                }
                if (checks == 12) {
                    var effect = mc.player.getEffect(MobEffects.NIGHT_VISION);
                    check(night.enabled().getAsBoolean() && DashClientClient.isNightVisionEnabled()
                            && effect != null && !effect.isVisible() && !effect.showIcon(), "night vision tick failed");
                    check(watermark.enabled().getAsBoolean() != wasWatermark
                            && DashHudLayout.enabled(DashHudLayout.Widget.WATERMARK) != wasWatermark, "HUD did not change");
                    photo(mc, "host-local-effects");
                    night.toggle().run();
                    watermark.toggle().run();
                }
                if (checks < 20) return;
                check(watermark.enabled().getAsBoolean() == wasWatermark
                        && DashHudLayout.enabled(DashHudLayout.Widget.WATERMARK) == wasWatermark
                        && !night.enabled().getAsBoolean() && !mc.player.hasEffect(MobEffects.NIGHT_VISION),
                        "Night Vision or Watermark did not restore");
                pass("PC 1 Night Vision effect applied and cleared by client ticks, Watermark toggled and restored");
                signal("resumed");
                next();
            } else if (stage == 8 && ready("updated") && readyForControl(mc)) {
                if (RECONFIG) check(mc.getConnection() != original, "play listener did not change");
                x = mc.player.getX(); y = mc.player.getY(); z = mc.player.getZ();
                photo(mc, "host-3d");
                f8(mc, MirrorSession::granted);
                check(MirrorSession.granted(), "F8 handoff failed");
                next();
            } else if (stage == 9) {
                moved |= Math.hypot(mc.player.getX()-x, mc.player.getZ()-z) > .35;
                jumped |= mc.player.getY() - y > .2;
                turned |= Math.abs(mc.player.getYRot()) > .2;
                if (moved && jumped && turned && ready("sent")) {
                    check(MirrorSession.granted() && mc.player.getInventory().getSelectedSlot() == 4, "control and hotbar slot");
                    pass("F8, manual movement, jump, yaw and item selection on PC 1");
                    photo(mc, "host-moved");
                    mc.options.keyLeft.setDown(true);
                    next();
                }
            } else if (stage == 10) {
                mc.options.keyLeft.setDown(false);
                check(!MirrorSession.granted(), "host keyboard should reclaim control");
                if (LATE) {
                    key(mc, GLFW.GLFW_KEY_F9);
                    check(!MirrorSession.hosting() && !MirrorSession.granted(), "F9 did not stop the host");
                    pass("F9 ends sharing while keeping the player connected");
                }
                signal("reclaimed");
                next();
            } else if (stage == 11 && ready("left") && !MirrorSession.hosting()) {
                check(mc.player.isAlive() && mc.level != null, "host world lost when PC 2 left");
                pass("PC 1 retained live world and original login after Esc on PC 2");
                signal("host-still-here");
                next();
            } else if (stage == 12 && ready("ack")) done(mc);
        }
    }

    private static final class CompanionViewer extends Test {
        private int seenTicks;
        private double x, z;
        private net.minecraft.client.CameraType initial;
        private net.minecraft.client.multiplayer.ClientLevel world;
        private void press(Minecraft mc, String label) {
            Button button = mc.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(b -> b.getMessage().equals(LanCompanion.label(label))).findFirst().orElseThrow();
            check(button.active && button.visible, "unavailable button " + label);
            button.onPress(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
        }
        private EditBox code(Minecraft mc) {
            return mc.screen.children().stream().filter(EditBox.class::isInstance)
                    .map(EditBox.class::cast).findFirst().orElseThrow();
        }
        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                if (!ready("invite")) return;
                String invite = Files.readString(pair.resolve("invite"));
                Files.delete(pair.resolve("invite"));
                initial = mc.options.getCameraType();
                mc.setScreen(new JoinMultiplayerScreen(mc.screen));
                press(mc, "open");
                check(mc.screen instanceof LanPairScreen, "Companion menu");
                press(mc, "viewer_open");
                check(mc.screen instanceof LanCompanionJoinScreen, "code screen");
                code(mc).setValue("not-an-invitation");
                press(mc, "viewer_connect");
                check(mc.screen instanceof LanCompanionJoinScreen && code(mc).getValue().isEmpty()
                        && mc.getConnection() == null, "rejection of invalid code");
                code(mc).setValue(invite);
                press(mc, "viewer_connect");
                check(mc.screen instanceof LanCompanionViewer, "valid invitation");
                pass("PC 2 Multiplayer, Companion, viewer button, invalid code rejection and one-use pairing");
                paired();
                next();
                return;
            }
            check(!mc.hasSingleplayerServer() && mc.getCurrentServer() == null, "viewer must not log in");
            if (stage == 6) {
                if (ticks < 15) return;
                check(mc.player == null && mc.level == null && mc.getConnection() == null
                        && initial == mc.options.getCameraType() && mc.screen instanceof LanCompanionJoinScreen
                        && code(mc).getValue().isEmpty(), "Esc cleanup");
                mc.screen.onClose();
                check(mc.screen instanceof LanPairScreen, "return to LAN Companion");
                mc.screen.onClose();
                check(mc.screen instanceof JoinMultiplayerScreen, "return to Multiplayer");
                mc.screen.onClose();
                check(mc.screen instanceof TitleScreen, "return to title");
                pass("Esc restores PC 2 title, perspective and disconnected state");
                done(mc);
                return;
            }
            check(mc.screen instanceof LanCompanionViewer, "lost companion screen");
            var view = (LanCompanionViewer) mc.screen;
            if (LATE && stage == 5 && ready("sent")) {
                if (view.reason == null) return;
                check(!view.hasControl() && mc.level == null && mc.getConnection() == null, "F9 viewer cleanup");
                view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                signal("left");
                pass("PC 2 released the scene after host F9");
                next();
                return;
            }
            check(view.reason == null, "companion view failed");
            if (mc.level == null || mc.player == null) return;
            check(mc.getConnection() != null && !mc.getConnection().getConnection().isConnected(), "unexpected TCP connection on viewer");
            if (stage == 2 && mc.level.getBlockState(Server.MARKER).is(Blocks.GOLD_BLOCK)
                    && SceneDisplayChecks.Hotbar.ready(mc.player) && ++seenTicks > 45) {
                check(!view.hasControl(), "initial permission");
                world = mc.level;
                view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_F5, 0, 0));
                check(initial != mc.options.getCameraType(), "PC 2 perspective must be independent");
                photo(mc, "companion-view");
                pass("standalone PC 2 rendered native scene and sanitized inventory, local F5");
                signal("seen");
                next();
            } else if (stage == 3 && ready("resumed") && SceneDisplayChecks.Hotbar.ready(mc.player) && ++seenTicks > 60) {
                if (!ready("travel-start") && !ready("hold-before-hop"))
                    check(world == mc.level && !view.hasControl(), "session changed while menu was open");
                if (!arrived(mc, view.hasControl(), view.hasVideo())) return;
                x = mc.player.getX(); z = mc.player.getZ();
                pass("same scene and HUD after host closed ClickGUI");
                signal("updated");
                next();
            } else if (stage == 4 && view.hasControl()) {
                view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_5, 0, 0));
                view.keyReleased(new KeyEvent(GLFW.GLFW_KEY_5, 0, 0));
                view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_W, 0, 0));
                view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_SPACE, 0, 0));
                next();
            } else if (stage == 5) {
                if (ticks <= 12) {
                    view.mouseMoved(120 + ticks, 100);
                    view.mouseMoved(124 + ticks, 100);
                }
                if (ticks == 12) {
                    view.keyReleased(new KeyEvent(GLFW.GLFW_KEY_W, 0, 0));
                    view.keyReleased(new KeyEvent(GLFW.GLFW_KEY_SPACE, 0, 0));
                }
                if (ticks >= 12 && !ready("sent") && Math.hypot(mc.player.getX()-x, mc.player.getZ()-z) > .2
                        && mc.player.getInventory().getSelectedSlot() == 4 && SceneDisplayChecks.Hotbar.ready(mc.player)) {
                    photo(mc, "companion-moved");
                    pass("replicated movement and server-selected hotbar are visible on PC 2");
                    signal("sent");
                }
                if (!LATE && ready("reclaimed") && !view.hasControl()) {
                    view.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                    signal("left");
                    next();
                }
            }
        }
    }

    private static final class Host extends Test {
        private double x, y, z;
        private boolean moved, turned, jumped;
        private String address;
        @Override void step(Minecraft mc) throws Exception {
            if (stage == 1) {
                if (!ready("port")) return;
                Inet4Address loop = (Inet4Address) InetAddress.getByAddress(new byte[]{127,0,0,1});
                int port = Integer.parseInt(Files.readString(pair.resolve("port")));
                check(port > 0 && port < 65536, "invalid port");
                address = "127.0.0.1:" + port;
                LanCompanion.start(mc, loop, address);
                pass("selected loopback-only endpoint");
                next();
                return;
            }
            check(stage >= 9 || LanCompanion.active(), "host closed " + LanCompanion.failure());
            if (stage == 2 && LanCompanion.invitation() != null) {
                write("invite", LanCompanion.invitation());
                next();
            } else if (stage == 3 && LanCompanion.paired()) {
                check(mc.level == null && mc.getConnection() == null && LanCompanion.invitation() == null,
                        "must pair before server login and retire code");
                paired();
                pass("one-use pairing before ordinary multiplayer login");
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
                        new ServerData("QA", address, ServerData.Type.OTHER), false, null);
                next();
            } else if (stage >= 4 && mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null) {
                var connection = mc.getConnection().getConnection();
                check(!mc.hasSingleplayerServer() && !connection.isMemoryConnection()
                        && connection.getRemoteAddress() instanceof InetSocketAddress remote && remote.getAddress().isLoopbackAddress()
                        && mc.getCurrentServer().ip.equals(address), "must be a real multiplayer connection to loopback");
                var p = mc.player;
                if (stage == 6) beforeHop(mc, LanCompanion.granted());
                if (stage == 4 && p.onGround() && ready("marker") && Math.abs(p.getX()+10.5) < .2) {
                    check(!LanCompanion.granted(), "view only by default");
                    x = p.getX(); y = p.getY(); z = p.getZ();
                    pass("real multiplayer game on PC2 without DashClient");
                    next();
                } else if (stage == 5 && ready("seen")) {
                    photo(mc, "host-3d");
                    next();
                } else if (stage == 6 && ready("updated") && readyForControl(mc)) {
                    x = p.getX(); y = p.getY(); z = p.getZ();
                    f8(mc, LanCompanion::granted);
                    check(LanCompanion.granted(), "F8 handoff");
                    next();
                } else if (stage == 7) {
                    moved |= Math.hypot(p.getX()-x, p.getZ()-z) > .35;
                    jumped |= p.getY() - y > .2;
                    turned |= Math.abs(p.getYRot()) > .2;
                    if (ticks % 100 == 0)
                        System.out.println("MULTI moved=" + moved + " jumped=" + jumped + " turned=" + turned + " grant=" + LanCompanion.granted());
                    if (moved && jumped && turned && ready("sent")) {
                        check(LanCompanion.granted(), "control unexpectedly revoked");
                        check(p.getInventory().getSelectedSlot() == 4, "selected slot not applied on PC 2");
                        pass("explicit F8, movement, jump and yaw");
                        photo(mc, "host-moved");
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
                    signal("host-still-here");
                    next();
                } else if (stage == 10 && ready("ack")) {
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
            } else if (stage == 4 && arrived(mc, view.hasControl(), view.hasVideo())) {
                display.afterTravel(mc);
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
