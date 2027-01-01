package com.dash.client.client;

import net.minecraft.world.effect.MobEffects;

import net.minecraft.world.item.Items;

import net.minecraft.world.item.ItemStack;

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
            case 92 -> { hudChecks(); hudScene(c); }
            case 110 -> capture(c, "SUNRISE");
            case 152 -> hudScene(c);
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
        require(DashHudLayout.Widget.values().length == 18, "Wrong HUD widgets");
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
    private static void hudScene(Minecraft mc) {
        var p = mc.player;
        var items = new net.minecraft.world.item.Item[]{Items.ENDER_PEARL, Items.GOLDEN_APPLE, Items.FIREWORK_ROCKET,
                Items.IRON_SWORD, Items.GOLDEN_CARROT, Items.ENCHANTED_GOLDEN_APPLE, Items.WIND_CHARGE, Items.COBWEB,
                Items.OBSIDIAN, Items.TOTEM_OF_UNDYING, Items.COOKED_BEEF, Items.SPLASH_POTION, Items.ARROW};
        for (int i=0; i<27; ++i) {
            var stack = new ItemStack(items[i%items.length]);
            stack.setCount(Math.min(stack.getMaxStackSize(), 1+(i*7)%63));
            p.getInventory().setItem(i+9,stack);
            if (i<3) p.getCooldowns().addCooldown(stack, 90 + 40*i);
        }
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,new ItemStack(Items.DIAMOND_HELMET));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,new ItemStack(Items.DIAMOND_CHESTPLATE));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,new ItemStack(Items.DIAMOND_LEGGINGS));
        p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET,new ItemStack(Items.DIAMOND_BOOTS));
        for (var type : java.util.List.of(MobEffects.ABSORPTION, MobEffects.SPEED, MobEffects.STRENGTH,
                MobEffects.FIRE_RESISTANCE, MobEffects.RESISTANCE, MobEffects.REGENERATION))
            p.addEffect(new net.minecraft.world.effect.MobEffectInstance(type, 3200, 1));
        DashHudLayout.notify("Dash", "HUD");
        DashHudLayout.notify("FreeLook", "Alt");
        DashHudLayout.notify("Zoom", "C");
    }

    private static void hudChecks() {
        var target = DashHudLayout.Widget.TARGET;
        var fps = DashHudLayout.Widget.FPS;
        require(DashHud.docked(fps), "default FPS");
        DashHudLayout.move(fps, 29, 35, 700, 400);
        require(!DashHud.docked(fps), "detach FPS");
        DashHudLayout.reset(fps);
        require(DashHud.docked(fps), "restore FPS");
        DashHudLayout.move(target, 275, 110, 700, 400);
        var snapshot = new java.util.Properties();
        DashHudLayout.capture(snapshot);
        DashHudLayout.resetPositions();
        DashHudLayout.apply(snapshot);
        require(Math.abs(DashHudLayout.positionX(target,700,400)-275)<1 &&
                Math.abs(DashHudLayout.positionY(target,700,400)-110)<1, "fixed target save");
        DashHudLayout.reset(target);
        for (int width : new int[]{320,480,640,960,1280}) {
            int height = Math.max(240, width*9/16);
            for (var widget : DashHudLayout.Widget.values()) {
                float x = DashHudLayout.positionX(widget,width,height), y = DashHudLayout.positionY(widget,width,height);
                require(x>=-.01 && y>=-.01 && x+DashHudLayout.displayedWidth(widget,width,height)<=width+.1 &&
                        y+DashHudLayout.displayedHeight(widget,width,height)<=height+.1, "widget bounds " + width + " " + widget);
            }
        }
    }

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
