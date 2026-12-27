package com.dash.client.client;

import com.dash.client.client.Atmosphere.Mode;
import com.dash.client.client.Atmosphere.Parameter;
import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.sky.DashSkyRenderer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11;

/** Test-only Fabric entrypoint. Always uses a new, single-player flat world. */
public final class AtmosphereSmoke implements ClientModInitializer {
    private enum Stage {
        PREPARE, BASELINE, SUNRISE, MIDNIGHT, NO_STARS, SETTINGS, RAIN, RESIZE, STORM, COSMIC, SUNSET,
        INTERRUPT, OFF, CONTROL, REPEAT_NIGHT, REPEAT_DAWN, RECONNECT, VERIFY
    }
    private static final Stage[] STAGES = Stage.values();
    private final String world = "dash-atmosphere-" + System.nanoTime();
    private final long deadline = System.nanoTime() + 300_000_000_000L;
    private final long[] times = new long[8192];
    private long previousFrame;
    private int index, ticks, frames, samples;
    private boolean created, done, opening;
    private boolean sawTransition;
    private float previousWeight;
    private CompletableFuture<?> commands;
    private final Properties defaults = new Properties();
    private String graphics;

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    @Override public void onInitializeClient() {
        Path fixture = Path.of(System.getProperty("dash.atmosphere.test")).toAbsolutePath().normalize();
        require(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().equals(fixture), "Wrong test directory");
        if (Boolean.getBoolean("dash.overlay.test")) {
            new OverlaySmoke().start();
            return;
        }
        if (Boolean.getBoolean("dash.wet.test")) {
            new WetWorldSmoke().start();
            return;
        }
        WorldRenderEvents.AFTER_ENTITIES.register(context -> frame());
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void frame() {
        if (done || ticks == 0) return;
        long now = System.nanoTime();
        if (ticks >= 43 && previousFrame != 0 && samples < times.length) times[samples++] = now - previousFrame;
        previousFrame = now;
        frames++;
        if (STAGES[index] == Stage.SUNRISE || STAGES[index] == Stage.MIDNIGHT) {
            float w = Atmosphere.modeWeight(STAGES[index] == Stage.SUNRISE ? 3 : 4);
            require(Float.isFinite(w) && w + .0001F >= previousWeight && w <= 1, "Transition discontinuity");
            previousWeight = w;
            if (w > .01F && w < .99F) sawTransition = true;
        }
    }

    private void tick(Minecraft c) {
        if (done) return;
        require(System.nanoTime() < deadline, "Timeout in " + STAGES[index]);
        if (!created && c.getOverlay() == null) {
            if (Boolean.getBoolean("dash.atmosphere.restart")) {
                require(Atmosphere.isModeEnabled(Mode.MIDNIGHT) && Math.abs(Atmosphere.value(Mode.MIDNIGHT, Parameter.STARS) - .67F) < .001F,
                        "Saved Midnight state was not restored after restarting");
                done = true;
                System.out.println("ATMOSPHERE PASS restart");
                c.stop();
                return;
            }
            created = true;
            c.options.pauseOnLostFocus = false;
            c.options.enableVsync().set(false);
            // A hands-off validation run must not switch to Minecraft's 30 FPS AFK cap.
            c.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
            c.options.framerateLimit().set(260);
            c.getFramerateLimitTracker().setFramerateLimit(260);
            c.options.guiScale().set(2);
            c.options.renderDistance().set(8);
            c.options.simulationDistance().set(5);
            c.resizeDisplay();
            c.getTutorial().setStep(TutorialSteps.NONE);
            c.createWorldOpenFlows().createFreshLevel(world,
                new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                        new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                new WorldOptions(20261216L, false, false), WorldPresets::createFlatWorldDimensions,
                c.screen == null ? new TitleScreen() : c.screen);
            return;
        }
        Stage stage = STAGES[index];
        if (stage == Stage.RECONNECT) {
            if (!opening) {
                opening = true;
                c.disconnectFromWorld(Component.literal("Isolated Atmosphere test"));
            } else if (c.level == null && c.getOverlay() == null) {
                c.setScreen(new TitleScreen());
                index++;
                c.createWorldOpenFlows().openWorld(world, () -> { throw new IllegalStateException("Could not reopen test world"); });
            }
            return;
        }
        if (c.getSingleplayerServer() == null || c.level == null || c.player == null || c.getOverlay() != null) return;
        if (stage == Stage.PREPARE && !c.player.onGround()) return;
        c.player.setYRot(-90); c.player.yRotO = -90;
        c.player.setXRot(0); c.player.xRotO = 0;
        if (ticks == 0) {
            frames = samples = 0;
            previousFrame = 0;
            previousWeight = 0;
            sawTransition = false;
            commands = null;
            enter(c, stage);
        }
        ticks++;
        if (stage == Stage.INTERRUPT && ticks == 6) Atmosphere.setCommandMode(5);
        if (commands != null && !commands.isDone()) return;
        if (commands != null) commands.join();
        boolean perf = switch (stage) {
            case BASELINE, SUNRISE, MIDNIGHT, CONTROL, REPEAT_DAWN, REPEAT_NIGHT -> true;
            default -> false;
        };
        if (ticks < (perf ? 114 : stage == Stage.PREPARE ? 120 : 43) || frames < 4) return;
        if (perf) {
            require(samples > 10, "Not enough frame samples");
            Arrays.sort(times, 0, samples);
            System.out.printf(Locale.ROOT, "ATMOSPHERE PERF %s median=%.3fms medianFPS=%.1f p95=%.3fms frames=%d%n",
                    stage, times[samples / 2] / 1e6, 1e9 / times[samples / 2], times[(int)(samples * .95)] / 1e6, samples);
        }
        if (stage == Stage.SUNRISE || stage == Stage.MIDNIGHT)
            require(sawTransition && previousWeight > .999F, "No continuous transition");
        if (stage == Stage.OFF) {
            require(!DashSkyRenderer.skyRenderedThisFrame() && !DashSkyRenderer.cloudsRenderedThisFrame()
                    && !DashSkyRenderer.cloudShadowsRenderedThisFrame() && !Atmosphere.isEnabled()
                    && Atmosphere.customSkyOpacity() == 0, "Off must restore vanilla sky, clouds and shadows");
            require(graphics.equals(graphicsFlags()), "Atmosphere changed graphics preferences");
        } else if (stage != Stage.PREPARE) {
            require(DashSkyRenderer.skyRenderedThisFrame(), "No custom sky for " + stage);
        }
        if (stage == Stage.RAIN) require(c.level.getRainLevel(1) > 0, "No rain");
        if (stage == Stage.RESIZE) require(c.getWindow().getWidth() == 1000 && c.getWindow().getHeight() == 600, "Resize failed");
        if (stage == Stage.VERIFY) require(Atmosphere.isModeEnabled(Mode.MIDNIGHT), "Mode lost on reconnect");
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL error in " + stage);
        if (stage != Stage.PREPARE && stage != Stage.VERIFY)
            Screenshot.grab(c.gameDirectory, stage.name() + ".png", c.getMainRenderTarget(), 1, message -> {});
        System.out.println("ATMOSPHERE PASS " + stage + " frames=" + frames + " size="
                + c.getWindow().getWidth() + "x" + c.getWindow().getHeight());
        if (stage == Stage.VERIFY) {
            done = true;
            Atmosphere.save();
            System.out.println("ATMOSPHERE SUCCESS");
            c.stop();
        } else {
            index++;
            ticks = 0;
        }
    }

    private static String graphicsFlags() {
        var g = DashGraphicsSettings.current();
        return g.sky() + "/" + g.clouds() + "/" + g.stars() + "/" + g.shadows();
    }

    private void enter(Minecraft c, Stage stage) {
        switch (stage) {
            case PREPARE -> {
                c.setScreen(null);
                c.options.hideGui = true;
                c.options.setCameraType(CameraType.FIRST_PERSON);
                graphics = graphicsFlags();
                Atmosphere.captureProfile(defaults);
                setupScene(c);
            }
            case BASELINE -> require(DashGraphicsSettings.current().sky() && DashGraphicsSettings.current().clouds(),
                    "Expected default Dash sky and clouds");
            case SUNRISE -> require(!Atmosphere.allowCommand("atmosphere 4") && Atmosphere.isModeEnabled(Mode.SUNRISE), "Command 4");
            case MIDNIGHT -> require(!Atmosphere.allowCommand("atmosphere 5") && Atmosphere.isModeEnabled(Mode.MIDNIGHT), "Command 5");
            case NO_STARS -> Atmosphere.setValue(Mode.MIDNIGHT, Parameter.STARS, 0);
            case SETTINGS -> {
                checkControls();
                Atmosphere.setCommandMode(4);
                c.setScreen(new AtmosphereScreen(null));
            }
            case RAIN -> {
                c.setScreen(null);
                var server = c.getSingleplayerServer();
                commands = server.submit(() -> server.overworld().setWeatherParameters(0, 6000, true, false));
            }
            case RESIZE -> {
                var server = c.getSingleplayerServer();
                commands = server.submit(() -> server.overworld().setWeatherParameters(6000, 0, false, false));
                c.getWindow().setWindowed(1000, 600);
                c.resizeDisplay();
            }
            case STORM -> {
                c.getWindow().setWindowed(1280, 720);
                c.resizeDisplay();
                Atmosphere.setCommandMode(1);
            }
            case COSMIC -> Atmosphere.setCommandMode(2);
            case SUNSET -> Atmosphere.setCommandMode(3);
            case INTERRUPT -> Atmosphere.setCommandMode(4);
            case OFF -> Atmosphere.toggle();
            case CONTROL -> Atmosphere.applyProfile(defaults);
            case REPEAT_NIGHT -> Atmosphere.setCommandMode(5);
            case REPEAT_DAWN -> Atmosphere.setCommandMode(4);
            case VERIFY -> {
                c.setScreen(null);
                require(Atmosphere.isModeEnabled(Mode.SUNRISE), "Sunrise mode lost on world reload");
                Atmosphere.setCommandMode(5);
                Atmosphere.setValue(Mode.MIDNIGHT, Parameter.STARS, .67F);
            }
            default -> throw new IllegalStateException("Unexpected stage");
        }
    }

    private void checkControls() {
        for (Mode mode : List.of(Mode.SUNRISE, Mode.MIDNIGHT)) {
            Atmosphere.setCommandMode(mode.ordinal() + 1);
            var controls = new ArrayList<DashModuleSettings.Control>();
            DashModuleSettings.atmosphere(controls);
            require(controls.size() == (mode == Mode.SUNRISE ? 9 : 8), "Incorrect Atmosphere control count");
            require(controls.stream().filter(c -> c.id().equals("atmosphere.wetWorld")).count() == 1,
                    "Wet World control missing or duplicated");
            require(controls.getFirst().options().size() == 6, "Missing mode choices");
            for (Parameter p : Parameter.values()) {
                String id = "atmosphere." + p.name().toLowerCase(Locale.ROOT);
                var control = controls.stream().filter(item -> item.id().equals(id)).findFirst();
                require(control.isPresent() == p.available(mode), "Visibility of " + p);
                if (control.isEmpty()) continue;
                var slider = control.get();
                require(!slider.setValue(Double.NaN), "Accepted NaN");
                for (double value : new double[]{slider.min(), slider.max(), p == Parameter.TRANSITION ? 1.2 : 37}) {
                    require(slider.setValue(value) && Math.abs(slider.number() - value) < .001, "Slider " + p);
                }
            }
            var saved = new Properties();
            Atmosphere.captureProfile(saved);
            Atmosphere.setCommandMode(0);
            Atmosphere.applyProfile(saved);
            require(Atmosphere.isModeEnabled(mode) && Math.abs(Atmosphere.value(mode, Parameter.SKY) - .37F) < .001F, "Profile " + mode);
            Atmosphere.applyProfile(new Properties());
            require(Atmosphere.isModeEnabled(mode), "Legacy profile compatibility");
        }
        Atmosphere.applyProfile(defaults);
    }

    // All world edits are limited to the new, disposable single-player fixture.
    private void setupScene(Minecraft c) {
        var server = c.getSingleplayerServer();
        commands = server.submit(() -> {
            var source = server.createCommandSourceStack().withSuppressedOutput();
            var dispatcher = server.getCommands();
            for (String line : List.of("time set 6000", "weather clear 600", "tp @a 0.5 -60 0.5 -90 0",
                    "fill 1 -61 -1 19 -61 1 dirt_path", "fill 5 -60 -4 5 -58 -4 oak_log",
                    "fill 5 -60 4 5 -58 4 oak_log", "setblock 5 -57 -4 torch", "setblock 5 -57 4 torch",
                    "fill 10 -60 -8 14 -57 -5 oak_planks hollow", "fill 9 -56 -9 15 -56 -4 spruce_planks",
                    "fill 10 -55 -8 14 -55 -5 spruce_planks", "fill 10 -59 -7 10 -58 -6 glass",
                    "setblock 11 -59 -7 lantern", "fill 16 -60 6 22 -56 12 cobblestone hollow",
                    "fill 15 -55 5 23 -55 13 spruce_planks", "fill 16 -54 6 22 -54 12 oak_planks",
                    "fill 16 -59 7 16 -58 9 glass", "setblock 17 -59 8 lantern", "fill 8 -60 2 8 -59 2 oak_fence",
                    "setblock 8 -58 2 torch", "fill 11 -60 -2 11 -59 -2 oak_fence", "setblock 11 -58 -2 torch"))
                dispatcher.performPrefixedCommand(source, line);
        });
    }
}
