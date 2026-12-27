package com.dash.client.client;

import com.dash.client.client.render.ShaderPackDefaults;
import com.dash.client.client.render.sky.DashSkyRenderer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.world.Difficulty;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11;

/** Remapped only into the validation mod. Uses a disposable integrated world with no network. */
final class WetWorldSmoke {
    private enum Stage {
        SETUP, DRY, WET, RESTORED, WET_AGAIN, SUNRISE, MIDNIGHT, GUI, RESIZE, RAIN, CLEAR,
        MOTION, SUBMERGED, RETURN, NORTH, EAST, SOUTH, WEST, LIGHTING, COSMIC, SUNSET, FINISH
    }
    private static final boolean SCENIC = "Scenic".equals(System.getProperty("dash.wet.qa"));
    private static final boolean BENCH = "Performance".equals(System.getProperty("dash.wet.qa"));
    private static final Stage[] STAGES = SCENIC
            ? new Stage[]{Stage.SETUP, Stage.NORTH, Stage.EAST, Stage.SOUTH, Stage.WEST, Stage.DRY,
                    Stage.WET, Stage.SUNRISE, Stage.MIDNIGHT, Stage.FINISH}
            : BENCH ? new Stage[]{Stage.SETUP, Stage.DRY, Stage.WET, Stage.RESTORED, Stage.WET_AGAIN,
                    Stage.RESTORED, Stage.WET_AGAIN, Stage.RESTORED, Stage.WET_AGAIN, Stage.FINISH}
            : new Stage[]{Stage.SETUP, Stage.DRY, Stage.WET, Stage.RESTORED, Stage.WET_AGAIN,
                    Stage.SUNRISE, Stage.MIDNIGHT, Stage.GUI, Stage.RESIZE, Stage.RAIN, Stage.CLEAR,
                    Stage.MOTION, Stage.SUBMERGED, Stage.RETURN, Stage.LIGHTING, Stage.COSMIC, Stage.SUNSET, Stage.FINISH};
    private final long deadline = System.nanoTime() + 280_000_000_000L;
    private final boolean pack = Boolean.getBoolean("dash.wet.iris");
    private final boolean restart = Boolean.getBoolean("dash.atmosphere.restart");
    private final long[] times = new long[6000];
    private long lastFrame;
    private int index, ticks, samples;
    private boolean started, done;
    private boolean capturedLightning;
    private CompletableFuture<?> setup;
    private DashModuleSettings.Control toggle;
    private final float startingYaw = Float.parseFloat(System.getProperty("dash.wet.yaw", "-90"));

    void start() {
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            long now = System.nanoTime();
            if (ticks > 35 && lastFrame > 0 && samples < times.length) times[samples++] = now - lastFrame;
            lastFrame = now;
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private static void check(boolean value, String reason) {
        if (!value) throw new IllegalStateException("Wet World validation: " + reason);
    }

    private void setWet(boolean value) {
        check(toggle.setValue(value) && toggle.bool() == value && Atmosphere.wetWorld() == value, "toggle");
    }

    private void tick(Minecraft c) {
        if (done) return;
        check(System.nanoTime() < deadline, "timeout " + STAGES[index]);
        if (!started && c.getOverlay() == null) {
            started = true;
            var controls = new ArrayList<DashModuleSettings.Control>();
            DashModuleSettings.atmosphere(controls);
            var found = controls.stream().filter(v -> v.id().equals("atmosphere.wetWorld")).toList();
            check(found.size() == 1 && !found.getFirst().setValue("yes"), "control shape");
            toggle = found.getFirst();
            check(toggle.bool() == restart, "Unexpected initial switch");
            if (restart) {
                check(Atmosphere.wetWorld(), "selection not restored from disk");
                System.out.println("WET RESTART PASS");
                c.stop(); done = true;
                return;
            }
            c.options.pauseOnLostFocus = false;
            c.options.enableVsync().set(false);
            c.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            c.options.framerateLimit().set(260);
            c.getFramerateLimitTracker().setFramerateLimit(260);
            c.options.guiScale().set(2);
            c.options.renderDistance().set(SCENIC ? 14 : 8);
            c.options.simulationDistance().set(5);
            c.options.hideGui = true;
            if (BENCH) c.getWindow().setWindowed(1920, 1080);
            c.resizeDisplay();
            c.getTutorial().setStep(TutorialSteps.NONE);
            c.createWorldOpenFlows().createFreshLevel("wet-test-" + System.nanoTime(),
                    new LevelSettings("Dash surface QA", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                            new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(20261227L, SCENIC, false), SCENIC
                            ? WorldPresets::createNormalWorldDimensions : WorldPresets::createFlatWorldDimensions,
                    c.screen == null ? new TitleScreen() : c.screen);
            return;
        }
        if (c.getSingleplayerServer() == null || c.level == null || c.player == null || c.getOverlay() != null) return;
        if (index == 0 && ticks == 0 && !c.player.onGround() && !c.player.isInWater()) return;
        Stage stage = STAGES[index];
        float yaw = switch (stage) {
            case NORTH -> 180;
            case WEST -> 90;
            case SOUTH -> 0;
            case MOTION -> -90 + ticks * 0.6F;
            default -> SCENIC ? startingYaw : -90;
        };
        float pitch = stage == Stage.LIGHTING ? -24 : SCENIC ? 14 : 10;
        c.player.setYRot(yaw); c.player.yRotO = yaw;
        c.player.setXRot(pitch); c.player.xRotO = pitch;
        if (ticks == 0) {
            setup = null;
            samples = 0;
            lastFrame = 0;
            switch (stage) {
                case SETUP -> setup(c);
                case DRY -> {
                    check(ShaderPackDefaults.active() == pack, "wrong active shader pipeline");
                    check(!pack || !DashSkyRenderer.skyRenderedThisFrame(), "overlapping default skies");
                }
                case WET, WET_AGAIN -> setWet(true);
                case RESTORED -> setWet(false);
                case SUNRISE -> {
                    var properties = new Properties();
                    Atmosphere.captureProfile(properties);
                    setWet(false);
                    Atmosphere.applyProfile(properties);
                    check(toggle.bool(), "profile restore");
                    Atmosphere.setCommandMode(4);
                }
                case MIDNIGHT -> Atmosphere.setCommandMode(5);
                case GUI -> {
                    c.options.hideGui = false;
                    c.setScreen(new AtmosphereScreen(null));
                }
                case RESIZE -> {
                    c.setScreen(null);
                    c.options.hideGui = true;
                    Atmosphere.setCommandMode(0);
                    c.getWindow().setWindowed(1000, 600);
                    c.resizeDisplay();
                }
                case RAIN -> {
                    var server = c.getSingleplayerServer();
                    setup = server.submit(() -> server.overworld().setWeatherParameters(0, 6000, true, false));
                }
                case CLEAR -> {
                    var server = c.getSingleplayerServer();
                    setup = server.submit(() -> server.overworld().setWeatherParameters(6000, 0, false, false));
                    setWet(false);
                }
                case MOTION -> {
                    setWet(true);
                    if (!MotionBlur.isEnabled()) MotionBlur.toggle();
                    check(MotionBlur.isEnabled(), "Motion Blur integration");
                }
                case SUBMERGED -> {
                    if (MotionBlur.isEnabled()) MotionBlur.toggle();
                    run(c, "fill -1 -60 -1 1 -57 1 glass hollow", "fill 0 -60 0 0 -58 0 water");
                }
                case RETURN -> run(c, "fill -1 -60 -1 1 -57 1 air");
                case NORTH, WEST, SOUTH, EAST -> check(!Atmosphere.wetWorld(), "world has unexpected wetness");
                case LIGHTING -> Atmosphere.setCommandMode(1);
                case COSMIC -> Atmosphere.setCommandMode(2);
                case SUNSET -> Atmosphere.setCommandMode(3);
                case FINISH -> {
                    Atmosphere.setCommandMode(0);
                    for (int i = 0; i < 6; ++i) setWet(i % 2 == 0);
                    setWet(true);
                }
            }
        }
        if (setup != null && !setup.isDone()) { ticks = 1; return; }
        if (setup != null) setup.join();
        if (stage == Stage.LIGHTING && !capturedLightning && Atmosphere.flash(System.nanoTime()) > .22F) {
            capturedLightning = true;
            Screenshot.grab(c.gameDirectory, "FLASH.png", c.getMainRenderTarget(), 1, message -> {});
        }
        boolean probe = pack && !BENCH && !SCENIC && switch (stage) {
            case DRY, SUNRISE, MIDNIGHT, LIGHTING, COSMIC, SUNSET, FINISH -> true;
            default -> false;
        };
        if (probe && ticks == 40) PackProbe.arm(stage.name());
        int duration = switch (stage) {
            case SETUP -> SCENIC ? 140 : 160;
            case DRY, WET, RESTORED, WET_AGAIN -> BENCH ? 145 : 92;
            case EAST, WEST, NORTH, SOUTH -> 80;
            case RAIN, CLEAR -> 120;
            default -> 50;
        };
        if (++ticks < duration) return;
        System.out.printf(Locale.ROOT, "WET STATE %s iris=%s sky=%s wet=%s size=%dx%d GL=%s%n", stage,
                ShaderPackDefaults.active(), DashSkyRenderer.skyRenderedThisFrame(),
                DashVisualEffects.wetRenderedThisFrame(), c.getMainRenderTarget().width, c.getMainRenderTarget().height,
                GL11.glGetString(GL11.GL_RENDERER));
        if (stage != Stage.SETUP) {
            check(ShaderPackDefaults.active() == pack, "pipeline changed in " + stage);
            boolean expectedWet = Atmosphere.wetWorld() && stage != Stage.SUBMERGED;
            check(expectedWet == DashVisualEffects.wetRenderedThisFrame(), "render mismatch " + stage);
            if (stage == Stage.SUBMERGED) check(c.player.isUnderWater(), "test camera above water");
            if (stage == Stage.SUNRISE || stage == Stage.MIDNIGHT ||
                    stage == Stage.COSMIC || stage == Stage.SUNSET || stage == Stage.LIGHTING) {
                check(DashSkyRenderer.skyRenderedThisFrame(), "missing custom sky " + stage);
            }
            if (probe) check(PackProbe.finished(stage.name()), "pack probe did not run " + stage);
            if (stage == Stage.FINISH && pack) check(!DashSkyRenderer.skyRenderedThisFrame(), "Iris sky not restored");
            if (stage == Stage.GUI) check(DashRenderManager.ready(), "Glintwein offline");
            if (stage == Stage.LIGHTING) check(capturedLightning, "no lightning pulse during the test");
            if (stage == Stage.RESIZE) check(c.getWindow().getWidth() == 1000, "resize");
            if (stage == Stage.RAIN) check(c.level.getRainLevel(1) > .30F, "no rain");
            int error = GL11.glGetError();
            check(error == GL11.GL_NO_ERROR, "GL error " + error + " in " + stage);
            if (stage != Stage.FINISH && !BENCH) Screenshot.grab(c.gameDirectory, stage.name() + ".png",
                    c.getMainRenderTarget(), 1, message -> {});
            if (samples > 10) {
                Arrays.sort(times, 0, samples);
                System.out.printf(Locale.ROOT, "WET PERF %s medianMs=%.3f fps=%.1f p95Ms=%.3f frames=%d%n", stage,
                        times[samples / 2] / 1e6, 1e9 / times[samples / 2], times[(int) (samples * .95)] / 1e6, samples);
            }
        }
        if (stage == Stage.FINISH) {
            System.out.println("WET SUCCESS");
            done = true; c.stop(); return;
        }
        ticks = 0; index++;
    }

    private void run(Minecraft c, String... commands) {
        var server = c.getSingleplayerServer();
        setup = server.submit(() -> {
            var source = server.createCommandSourceStack().withSuppressedOutput();
            for (String command : commands) server.getCommands().performPrefixedCommand(source, command);
        });
    }

    private void setup(Minecraft c) {
        var server = c.getSingleplayerServer();
        var start = c.player.blockPosition();
        setup = server.submit(() -> {
            var source = server.createCommandSourceStack().withSuppressedOutput();
            if (SCENIC) {
                int y = server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        start.getX(), start.getZ()) + Integer.getInteger("dash.wet.elevation", 16);
                for (String command : List.of("time set 1750", "gamerule minecraft:advance_time false",
                        "weather clear 600", "gamemode spectator @a",
                        "tp @a " + start.getX() + " " + y + " " + start.getZ() + " -90 14"))
                    server.getCommands().performPrefixedCommand(source, command);
                return;
            }
            for (String command : List.of("time set 2000", "gamerule minecraft:advance_time false",
                    "weather clear 600", "tp @a 0.5 -60 0.5 -90 10",
                    "fill -1 -61 -4 27 -61 4 stone_bricks", "fill 0 -61 -1 24 -61 1 andesite",
                    "fill 1 -61 2 20 -61 3 dirt_path", "fill 1 -61 -3 21 -61 -2 stone",
                    "fill 3 -62 -5 28 -62 -20 sand", "fill 3 -61 -5 28 -61 -20 water",
                    "fill 4 -60 3 4 -58 3 oak_log", "setblock 4 -57 3 lantern",
                    "fill 8 -60 -3 8 -58 -3 dark_oak_log", "setblock 8 -57 -3 lantern",
                    "fill 14 -60 3 14 -58 3 oak_log", "setblock 14 -57 3 lantern",
                    "fill 13 -60 6 19 -57 11 oak_planks hollow", "fill 12 -56 5 20 -56 12 spruce_planks",
                    "fill 13 -55 6 19 -55 11 spruce_planks", "fill 13 -59 7 13 -58 9 glass",
                    "setblock 14 -59 8 lantern", "fill 24 -60 -4 28 -56 2 stone_bricks hollow",
                    "fill 23 -55 -5 29 -55 3 spruce_planks", "fill 24 -54 -4 28 -54 2 spruce_planks",
                    "fill 24 -59 -2 24 -58 0 glass", "setblock 25 -59 -1 lantern",
                    "fill 11 -60 -2 11 -59 -2 dark_oak_fence", "setblock 11 -58 -2 lantern",
                    "fill 7 -60 8 7 -55 8 oak_log", "fill 5 -56 6 9 -54 10 oak_leaves[persistent=true] keep",
                    "fill 6 -53 7 8 -53 9 oak_leaves[persistent=true]",
                    "fill 23 -60 -7 23 -55 -7 oak_log", "fill 21 -56 -9 25 -54 -5 oak_leaves[persistent=true] keep"))
                server.getCommands().performPrefixedCommand(source, command);
        });
    }
}
