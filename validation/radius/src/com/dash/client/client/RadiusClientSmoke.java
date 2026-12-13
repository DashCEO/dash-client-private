package com.dash.client.client;

import com.dash.client.client.RadiusVisualizer.ItemKind;
import com.dash.client.client.RadiusVisualizer.ItemSettings;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/** Fixture-only test mod. Never reads or launches a third-party server or account store. */
public final class RadiusClientSmoke implements ClientModInitializer {
    private enum Stage { BASELINE, MAIN, OFFHAND, ITEM_HIDDEN, MEMBRANE, GUI, PAUSED, RESUMED, DISABLED, RESIZED, DISCONNECT }
    private static RadiusClientSmoke instance;
    private final Map<String, String> checks = new LinkedHashMap<>();
    private final Map<String, Integer> pixels = new LinkedHashMap<>();
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
    private boolean requested, initialized, entered, done, captureQueued;
    private int readyTicks, ticks, assertions;
    private Stage stage = Stage.BASELINE;
    private Set<Integer> baseline = Set.of();
    private String pendingCapture;
    private volatile Shot shot;
    private volatile Throwable failure;

    @Override public void onInitializeClient() {
        require(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize()
                .equals(fixture().resolve("run").toAbsolutePath().normalize()), "Private radius fixture required");
        instance = this;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (done) return;
        try {
            require(System.nanoTime() < deadline, "Radius fixture deadline exceeded");
            if (failure != null) throw new IllegalStateException("Radius frame capture failed", failure);
            if (!requested && client.screen instanceof AccessibilityOnboardingScreen) {
                client.options.onboardingAccessibilityFinished(); client.setScreen(new TitleScreen());
            }
            if (!requested && client.screen instanceof TitleScreen && client.getOverlay() == null) {
                requested = true;
                if (Boolean.getBoolean("dash.radius.verifyRestart")) {
                    var s = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
                    require(s.radiusScale() == 1.25 && s.color() == 0x8852a7f9
                            && !RadiusVisualizer.isEnabled(), "Actual JVM restart did not restore the persisted radius settings");
                    checks.put("actualRestart", "production register loaded previous JVM's radius scale, color and disabled state");
                    finish(client, null); return;
                }
                client.options.pauseOnLostFocus = false; client.options.hideGui = false;
                client.getTutorial().setStep(TutorialSteps.NONE);
                client.createWorldOpenFlows().createFreshLevel("radius-" + System.nanoTime(),
                        new LevelSettings("Dash radius isolated test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(20261213L, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
                return;
            }
            if (stage == Stage.DISCONNECT && initialized) {
                if (!entered) { entered = true; client.getConnection().getConnection().disconnect(Component.literal("Private radius test complete")); }
                if (client.level == null && client.getOverlay() == null) {
                    checks.put("disconnect", "actual local world disconnected without a stale world renderer");
                    var s = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
                    require(RadiusVisualizer.update(ItemKind.ENDER_EYE, new ItemSettings(true, 1.25, s.fillOpacity(), s.outlineThickness(), 0xff52a7f9)), "Restart fixture values could not be persisted");
                    RadiusVisualizer.setEnabled(false); finish(client, null);
                }
                return;
            }
            if (client.player == null || client.level == null || client.getOverlay() != null) return;
            if (client.screen != null && stage != Stage.GUI) return;
            if (!initialized) {
                if (!client.player.onGround() || ++readyTicks < 30) return;
                initialize(client); initialized = true;
            }
            client.player.setYRot(0); client.player.yRotO = 0;
            client.player.setXRot(35); client.player.xRotO = 35;
            if (!entered) { entered = true; ticks = 0; captureQueued = false; enter(client); }
            if (shot != null) { Shot received = shot; shot = null; accept(client, received); return; }
            ticks++;
            if (stage == Stage.PAUSED) require(SaveMode.isPaused()
                    && client.getConnection().getConnection().isConnected(), "Pause changed the local game connection");
            if (stage == Stage.RESUMED && ticks >= 5) require(!SaveMode.isPaused() && RadiusVisualizer.isEnabled(), "Resume did not restore the real module");
            if (stage == Stage.RESIZED && ticks >= 5) require(client.getWindow().getWidth() == 1000
                    && client.getWindow().getHeight() == 600, "Actual radius test window failed to resize");
            if (!captureQueued && ticks >= 18) { captureQueued = true; pendingCapture = stage.name().toLowerCase(java.util.Locale.ROOT); }
        } catch (Throwable problem) { problem.printStackTrace(); finish(client, problem); }
    }

    private void initialize(Minecraft client) throws Exception {
        require(client.getSingleplayerServer() != null && !client.getSingleplayerServer().isPublished()
                && client.getConnection().getConnection().isMemoryConnection(), "Unpublished in-process test world required");
        RadiusVisualizer.setEnabled(true);
        require(RadiusVisualizer.isEnabled(), "Real radius module could not be enabled");
        EnumMap<ItemKind, ItemSettings> defaults = new EnumMap<>(ItemKind.class);
        int[] expectedColors = {0x8800ffff, 0x88ffffff, 0x88ff7f00, 0x880000ff};
        int[] expectedFill = {570490879, 587202559, 587169536, 570425599};
        double[] expectedRadii = {10, 10, 10, 2};
        int index = 0;
        for (ItemKind kind : ItemKind.values()) {
            ItemSettings settings = RadiusVisualizer.settings(kind); defaults.put(kind, settings);
            require(settings.show() && settings.radiusScale() == 1, "Source item visibility/scale default changed: " + kind);
            require(settings.color() == expectedColors[index], "Source outline color changed: " + kind);
            var main = RadiusVisualizer.preview(new ItemStack(item(kind)), ItemStack.EMPTY);
            var off = RadiusVisualizer.preview(ItemStack.EMPTY, new ItemStack(item(kind)));
            require(main != null && off != null && main.kind() == kind && off.kind() == kind, "Main/offhand recognition failed: " + kind);
            require(main.radius() == expectedRadii[index] && main.color() == expectedColors[index]
                    && main.fillColor() == expectedFill[index], "Source radius/fill/outline not preserved: " + kind);
            require(RadiusVisualizer.preview(null, new ItemStack(item(kind))) != null, "Null main hand prevented a valid offhand: " + kind);
            require(RadiusVisualizer.update(kind, new ItemSettings(false, 1, settings.fillOpacity(), settings.outlineThickness(), settings.color())), "Per-item visibility update failed");
            require(RadiusVisualizer.preview(new ItemStack(item(kind)), ItemStack.EMPTY) == null, "Disabled item's preview remained visible: " + kind);
            require(RadiusVisualizer.update(kind, settings), "Could not restore source item settings"); index++;
        }
        require(RadiusVisualizer.preview(null, null) == null && RadiusVisualizer.preview(ItemStack.EMPTY, ItemStack.EMPTY) == null, "Empty/null hands produced geometry");
        require(RadiusVisualizer.preview(new ItemStack(Items.STONE), new ItemStack(Items.STONE)) == null, "Unrelated vanilla item produced geometry");
        require(RadiusVisualizer.preview(new ItemStack(Items.SUGAR), new ItemStack(Items.ENDER_EYE)).kind() == ItemKind.ENDER_EYE,
                "Original cross-hand item priority changed");
        require(RadiusVisualizer.preview(new ItemStack(Items.FIRE_CHARGE), new ItemStack(Items.SUGAR)).kind() == ItemKind.SUGAR,
                "Source sugar/fire-charge priority changed");
        checks.put("itemSelection", "four source radii/colors; both hands; null/empty/unrelated; source priority; independent visibility");

        double x = client.player.getX(), y = client.player.getY(), z = client.player.getZ();
        double oldX = client.player.xOld, oldY = client.player.yOld, oldZ = client.player.zOld;
        try {
            client.player.xOld = x; client.player.yOld = y; client.player.zOld = z;
            client.player.setPos(x + 4, y + 2, z + 8);
            Vec3 center = RadiusVisualizer.interpolatedCenter(client.player, .25f);
            require(center != null && Math.abs(center.x - (x + 1)) < 1e-6 && Math.abs(center.z - (z + 2)) < 1e-6,
                    "World-space center did not interpolate actual player positions");
            require(Math.abs(center.y - (y + .5 + client.player.getBbHeight() - 1.4)) < 1e-5,
                    "Source player-relative vertical offset changed");
        } finally {
            client.player.setPos(x, y, z); client.player.xOld = oldX; client.player.yOld = oldY; client.player.zOld = oldZ;
        }
        checks.put("interpolation", "actual LocalPlayer previous/current XYZ at partial=.25; source relative height");

        var module = DashClientClient.dashboardModules().stream()
                .filter(m -> m.id().replace(" ", "").equals("RadiusVisualizer")).findFirst().orElseThrow();
        require(module.category().equals("Render"), "Radius module did not join actual Render category");
        var controls = DashModuleSettings.controls(module);
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.COLOR).count() == 4, "Four independent item colors were not exposed");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.SLIDER).count() >= 12, "Independent scale/opacity/thickness controls are missing");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.TOGGLE).count() >= 5, "Master/per-item toggles are missing");
        for (var control : controls) {
            Object before = control.value().get();
            switch (control.kind()) {
                case TOGGLE -> require(control.setValue(!control.bool()) && control.bool() != (Boolean) before, "Toggle not connected: " + control.id());
                case SLIDER -> require(control.setValue(control.min()) && Math.abs(control.number() - control.min()) < 1e-5, "Slider not connected: " + control.id());
                case COLOR -> require(control.setValue(0xffff00ff) && (control.color() & 0xffffff) == 0xff00ff, "Color not connected: " + control.id());
                default -> throw new AssertionError("Unexpected placeholder control: " + control.id());
            }
            require(control.setValue(before), "Control could not restore actual previous value: " + control.id());
        }
        require(DashModuleBindings.bindingFor(module.id()) != null, "Actual module keybind was not registered");
        var original = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
        require(DashProfiles.manage(client, "save", "RadiusQA").contains("Збережено"), "Existing Configs could not save RadiusVisualizer");
        require(RadiusVisualizer.update(ItemKind.ENDER_EYE, new ItemSettings(false, 1.5, .7, 2, 0xff123456)), "Profile-change fixture failed");
        require(DashProfiles.manage(client, "load", "RadiusQA").contains("Завантажено"), "Existing Configs could not load RadiusVisualizer");
        require(RadiusVisualizer.settings(ItemKind.ENDER_EYE).equals(original) && RadiusVisualizer.isEnabled(), "Configs failed to restore item settings/module state");
        checks.put("clickguiConfigs", controls.size() + " real interactive settings; registered keybind; real Configs save/load");

        for (ItemKind kind : ItemKind.values()) {
            require(RadiusVisualizer.update(kind, new ItemSettings(true, .35, .5, 3, 0xffff00ff)), "Render-test settings failed: " + kind);
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        RadiusVisualizer.setEnabled(false);
        hold(client, Items.ENDER_EYE, null);
    }

    private static Item item(ItemKind kind) {
        return switch (kind) { case ENDER_EYE -> Items.ENDER_EYE; case SUGAR -> Items.SUGAR;
            case FIRE_CHARGE -> Items.FIRE_CHARGE; case PHANTOM_MEMBRANE -> Items.PHANTOM_MEMBRANE; };
    }
    private static void hold(Minecraft client, Item main, Item off) {
        client.player.setItemInHand(InteractionHand.MAIN_HAND, main == null ? ItemStack.EMPTY : new ItemStack(main));
        client.player.setItemInHand(InteractionHand.OFF_HAND, off == null ? ItemStack.EMPTY : new ItemStack(off));
    }
    private void enter(Minecraft client) throws Exception {
        switch (stage) {
            case MAIN -> RadiusVisualizer.setEnabled(true);
            case OFFHAND -> hold(client, null, Items.SUGAR);
            case ITEM_HIDDEN -> {
                var s = RadiusVisualizer.settings(ItemKind.SUGAR);
                require(RadiusVisualizer.update(ItemKind.SUGAR, new ItemSettings(false, s.radiusScale(), s.fillOpacity(), s.outlineThickness(), s.color())), "Sugar hide failed");
            }
            case MEMBRANE -> {
                hold(client, Items.PHANTOM_MEMBRANE, null);
                var s = RadiusVisualizer.settings(ItemKind.PHANTOM_MEMBRANE);
                require(RadiusVisualizer.update(ItemKind.PHANTOM_MEMBRANE, new ItemSettings(true, .75, s.fillOpacity(), s.outlineThickness(), s.color())), "Membrane render scale failed");
            }
            case GUI -> {
                var screen = new DashDashboardScreen(); client.setScreen(screen);
                ((EditBox) field(screen, "search")).setValue("Radius");
                Field popup = DashDashboardScreen.class.getDeclaredField("popup"); popup.setAccessible(true);
                @SuppressWarnings({"unchecked", "rawtypes"}) Object none = Enum.valueOf((Class) popup.getType(), "NONE"); popup.set(screen, none);
            }
            case PAUSED -> { client.setScreen(null); hold(client, Items.ENDER_EYE, null); PauseManager.pause(client); }
            case RESUMED -> require(!ClientSendMessageEvents.ALLOW_COMMAND.invoker().allowSendCommandMessage("resume"), "Existing local /resume was not handled");
            case DISABLED -> RadiusVisualizer.setEnabled(false);
            case RESIZED -> { RadiusVisualizer.setEnabled(true); GLFW.glfwSetWindowSize(client.getWindow().handle(), 1000, 600); }
            default -> { }
        }
    }
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private void accept(Minecraft client, Shot received) {
        if (stage == Stage.GUI) client.setScreen(null);
        if (stage == Stage.BASELINE) baseline = received.mask();
        Set<Integer> changed = new LinkedHashSet<>(received.mask()); changed.removeAll(baseline);
        pixels.put(received.name(), changed.size());
        switch (stage) {
            case MAIN, OFFHAND, MEMBRANE, RESUMED -> require(changed.size() >= 20, "No colored world geometry in " + stage + ": " + changed.size());
            case ITEM_HIDDEN, PAUSED, DISABLED -> require(changed.size() < 20, "Radius geometry remained visible in " + stage + ": " + changed.size());
            case RESIZED -> require(received.mask().size() >= 20, "Radius did not render after resize");
            default -> { }
        }
        checks.put(received.name(), "frame captured; changed magenta pixels=" + changed.size());
        LogUtils.getLogger().info("DASH_RADIUS_TEST stage={} changed_pixels={}", received.name(), changed.size());
        stage = Stage.values()[stage.ordinal() + 1]; entered = false; ticks = 0; captureQueued = false;
    }
    public static void frameRendered() {
        var smoke = instance;
        if (smoke == null || smoke.done || smoke.pendingCapture == null) return;
        String name = smoke.pendingCapture; smoke.pendingCapture = null;
        Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget(), image -> {
            try (image) {
                Path png = fixture().resolve("screenshots").resolve(name + ".png"); Files.createDirectories(png.getParent()); image.writeToFile(png);
                var frame = ImageIO.read(png.toFile()); Set<Integer> mask = new LinkedHashSet<>();
                for (int y = 64; y < frame.getHeight() - 64; y++) for (int x = 0; x < frame.getWidth(); x++) {
                    int rgb = frame.getRGB(x, y), r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                    if (r > 120 && b > 120 && r - g > 45 && b - g > 45) mask.add(y * frame.getWidth() + x);
                }
                smoke.shot = new Shot(name, mask);
            } catch (Throwable problem) { smoke.failure = problem; }
        });
    }
    private void finish(Minecraft client, Throwable problem) {
        if (done) return; done = true;
        try { Files.writeString(fixture().resolve(Boolean.getBoolean("dash.radius.verifyRestart") ? "restart-result.txt" : "result.txt"),
                "success=" + (problem == null) + "\nassertions=" + assertions + "\nchecks=" + checks + "\nchangedPixels=" + pixels + "\nfailure=" + problem + "\n"); }
        catch (Exception writeProblem) { writeProblem.printStackTrace(); }
        client.stop();
    }
    private void require(boolean condition, String problem) { assertions++; if (!condition) throw new AssertionError(problem); }
    private static Path fixture() { return Path.of(System.getProperty("dash.radius.fixture.dir")); }
    private record Shot(String name, Set<Integer> mask) {}
}
