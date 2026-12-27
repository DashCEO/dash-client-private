package com.dash.client.client;

import com.dash.client.client.render.sky.DashSkyRenderer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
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
public final class VisualsSmoke implements ClientModInitializer {
    private static final Map<String,Set<String>> CATALOG = Map.of(
            "Visuals", Set.of("Jump Circles", "Motion Blur", "Atmosphere", "Cosmic Sky", "No Fire",
                    "Target ESP", "Target Render", "Hit Particles", "Zoom", "Freelook"),
            "FT Helper", Set.of("FTHelper", "RadiusVisualizer", "TNT Timer"),
            "Render", Set.of("Auto Chunk Reload", "Ore Highlight", "Night Vision", "Background Blur", "No Render"),
            "Cosmetics", Set.of("China Hat", "Wings", "Goth Skin"),
            "HUD", Set.of("Watermark", "Target HUD", "FPS Counter", "Keystrokes", "Totem Counter",
                    "Potion HUD", "Armor HUD", "Hit Feedback"));
    private final long deadline = System.nanoTime() + 300_000_000_000L;
    private CompletableFuture<?> commands;
    private boolean created, done;
    private int ticks, frames;

    private static void require(boolean condition, String msg) {
        if (!condition) throw new AssertionError(msg);
    }

    @Override public void onInitializeClient() {
        var isolated = Path.of(System.getProperty("dash.visuals.test")).toAbsolutePath().normalize();
        require(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().equals(isolated), "Test directory mismatch");
        require(FabricLoader.getInstance().isModLoaded("dash-visuals")
                && !FabricLoader.getInstance().isModLoaded("dash-client"), "Visuals must load independently");
        System.out.println("VISUALS PASS isolated identity, full client not loaded");
        if (Boolean.getBoolean("dash.overlay.test")) {
            new OverlaySmoke().start();
            return;
        }
        if (Boolean.getBoolean("dash.wet.test") && !Boolean.getBoolean("dash.visuals.keys")) {
            new WetWorldSmoke().start();
            return;
        }
        WorldRenderEvents.AFTER_ENTITIES.register(context -> frames++);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft c) {
        if (done) return;
        require(System.nanoTime() < deadline, "Timed out at tick " + ticks);
        if (c.getOverlay() != null) return;
        if (!created) {
            if (Boolean.getBoolean("dash.atmosphere.restart")) {
                VisualsControlsProbe.verifyRestore();
                done = true;
                c.stop();
                return;
            }
            created = true;
            c.options.pauseOnLostFocus = false;
            c.options.enableVsync().set(false);
            c.options.guiScale().set(2);
            c.options.renderDistance().set(8);
            c.options.simulationDistance().set(5);
            c.resizeDisplay();
            c.getTutorial().setStep(TutorialSteps.NONE);
            c.createWorldOpenFlows().createFreshLevel("visuals-" + System.nanoTime(),
                new LevelSettings("VisualsTest", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                        new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                new WorldOptions(20261216L, false, false), WorldPresets::createFlatWorldDimensions,
                c.screen == null ? new TitleScreen() : c.screen);
            return;
        }
        if (c.getSingleplayerServer() == null || c.level == null || c.player == null) return;
        if (ticks == 0 && !c.player.onGround()) return;
        if (commands != null && !commands.isDone()) return;
        if (commands != null) commands.join();
        c.player.setYRot(-90); c.player.yRotO = -90;
        c.player.setXRot(0); c.player.xRotO = 0;
        switch (++ticks) {
            case 1 -> {
                c.setScreen(null);
                c.options.hideGui = false;
                c.options.setCameraType(CameraType.FIRST_PERSON);
                setupScene(c);
            }
            case 50 -> {
                checkModules(c);
                VisualsControlsProbe.controls(c);
                HudSettings.setLanguage(DashLanguage.UKRAINIAN);
                Atmosphere.setCommandMode(4);
            }
            case 65 -> VisualsControlsProbe.checkItems(c);
            case 84 -> VisualsControlsProbe.checkGeometry(c);
            case 90 -> VisualsControlsProbe.reset(c);
            case 110 -> capture(c, "SUNRISE");
            case 115 -> Atmosphere.setCommandMode(5);
            case 175 -> capture(c, "MIDNIGHT");
            case 180 -> c.setScreen(new DashDashboardScreen());
            case 207 -> capture(c, "MENU");
            case 212 -> {
                c.setScreen(null);
                Atmosphere.setCommandMode(1);
            }
            case 276 -> capture(c, "LIGHTING");
            case 281 -> Atmosphere.setCommandMode(0);
            case 340 -> {
                require(!DashSkyRenderer.skyRenderedThisFrame(), "Expected vanilla sky");
                done = true;
                System.out.println("VISUALS SUCCESS modules=29 frames=" + frames);
                c.stop();
            }
        }
    }

    private void capture(Minecraft c, String name) {
        if (!name.equals("MENU")) require(DashSkyRenderer.skyRenderedThisFrame(), "Missing sky " + name);
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Render error " + name);
        Screenshot.grab(c.gameDirectory, name + ".png", c.getMainRenderTarget(), 1, message -> {});
        System.out.println("VISUALS PASS " + name);
    }

    private void checkModules(Minecraft c) {
        var registry = DashClientClient.dashboardModules();
        var groups = registry.stream().collect(Collectors.groupingBy(m -> m.category(),
                Collectors.mapping(m -> m.id(), Collectors.toSet())));
        require(registry.size() == 29 && groups.equals(CATALOG), "Wrong module set " + groups);
        require(DashHudLayout.Widget.values().length == 9, "Wrong HUD widgets");
        require(DashConfigSession.root().getFileName().toString().equals("dash-visuals"), "Shared configuration");
        if (java.nio.file.Files.exists(c.gameDirectory.toPath().resolve("config/full-client-sentinel"))) {
            require(HudSettings.profile().scale() == .75F && HudSettings.profile().opacity() == 1.0F,
                    "The full client's HUD config leaked into Visuals");
            System.out.println("VISUALS PASS full client HUD ignored");
        }
        Atmosphere.setCommandMode(0);
        for (var m : registry) {
            require(DashModuleBindings.bindingFor(m) != null, "Missing shortcut " + m.id());
            for (var ctl : DashModuleSettings.controls(m)) require(ctl.value().get() != null, "Missing value " + ctl.id());
            boolean original = m.enabled().getAsBoolean();
            m.toggle().run();
            require(m.enabled().getAsBoolean() != original, "Toggle failed " + m.id());
            m.toggle().run();
            require(m.enabled().getAsBoolean() == original, "Restore failed " + m.id());
            System.out.println("VISUALS PASS toggle " + m.id());
        }
        String name = "Visuals QA";
        var map = DashClientClient.profileModules();
        require(DashProfiles.manage(c, "save", name).startsWith("Збережено"), "Profile save failed");
        registry.getFirst().toggle().run();
        require(DashProfiles.manage(c, "load", name).startsWith("Завантажено"), "Profile load failed");
        require(map.equals(DashClientClient.profileModules()), "Incorrect profile state");
        System.out.println("VISUALS PASS profile");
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
