package com.dash.client.client;

import net.minecraft.world.item.component.ItemLore;
import net.minecraft.core.component.DataComponents;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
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
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL33C;

/** Fixture-only test mod. Never reads or launches a third-party server or account store. */
public final class RadiusClientSmoke implements ClientModInitializer {
    private enum Stage {
        BASELINE, MAIN, OFFHAND, ITEM_HIDDEN, EYE_OFF, SUGAR_MAIN, SLAB, PEARL, MEMBRANE, GUI,
        DISABLED, RESIZED, PAUSE_DIALOG, CONFIRM, PAUSED, DISCONNECT, RECONNECT
    }
    private final String worldName = "radius-" + System.nanoTime();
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
    private BlockPos slab;
    private double groundY;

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
                    require(!SaveMode.isPaused() && ItemRadius.isEnabled() && option("measure").bool(),
                            "Actual JVM restart did not restore the active module and measurement setting");
                    Properties loaded = new Properties();
                    ItemRadius.capture(loaded);
                    require("1.25".equals(loaded.getProperty("radius.ender_eye.scale"))
                            && option("ender_eye.color").color() == 0xff52a7f9
                            && ItemRadius.radius(ItemRadius.select(stack(Items.ENDER_EYE), ItemStack.EMPTY)) == 10,
                            "JVM restart changed a saved value or rescaled the fixed eye radius");
                    checks.put("actualRestart", "new JVM active, radius enabled, diagnostics restored, legacy scale saved, eye=10");
                    finish(client, null); return;
                }
                client.options.pauseOnLostFocus = false; client.options.hideGui = false;
                client.getTutorial().setStep(TutorialSteps.NONE);
                client.createWorldOpenFlows().createFreshLevel(worldName,
                        new LevelSettings("Dash radius isolated test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(20261213L, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
                return;
            }
            if (stage == Stage.DISCONNECT && initialized) {
                if (!entered) { entered = true; client.disconnectFromWorld(Component.literal("Private radius test reconnect")); return; }
                if (client.level == null && client.getOverlay() == null) {
                    require(SaveMode.isPaused(), "Disconnect incorrectly resumed Dash");
                    checks.put("disconnect", "paused after actual local world disconnect");
                    stage = Stage.RECONNECT; entered = false;
                    client.setScreen(new TitleScreen());
                    client.createWorldOpenFlows().openWorld(worldName,
                            () -> finish(client, new AssertionError("Unable to reopen private world")));
                }
                return;
            }
            if (client.player == null || client.level == null || client.getOverlay() != null) return;
            if (client.screen != null && stage != Stage.GUI && stage != Stage.PAUSE_DIALOG
                    && stage != Stage.CONFIRM && stage != Stage.PAUSED) return;
            if (!initialized) {
                if (!client.player.onGround() || ++readyTicks < 30) return;
                initialize(client); initialized = true;
            }
            float yaw = switch (stage) { case OFFHAND -> 90; case EYE_OFF -> 180; case SUGAR_MAIN -> -90; case RESIZED -> 45; default -> 0; };
            float pitch = switch (stage) { case MAIN, SUGAR_MAIN -> 16; case OFFHAND -> 58; case EYE_OFF -> 20; case RESIZED -> 48; default -> 35; };
            client.player.setYRot(yaw); client.player.yRotO = yaw;
            client.player.setXRot(pitch); client.player.xRotO = pitch;
            if (!entered) { entered = true; ticks = 0; captureQueued = false; enter(client); }
            if (shot != null) { Shot received = shot; shot = null; accept(client, received); return; }
            ticks++;
            if (stage == Stage.PAUSED || stage == Stage.RECONNECT) require(SaveMode.isPaused()
                    && client.getConnection().getConnection().isConnected(), "Pause changed the local game connection");
            if (stage == Stage.RESIZED && ticks >= 5) require(client.getWindow().getWidth() == 1000
                    && client.getWindow().getHeight() == 600, "Actual radius test window failed to resize");
            if (!captureQueued && ticks >= 18) { captureQueued = true; pendingCapture = stage.name().toLowerCase(java.util.Locale.ROOT); }
        } catch (Throwable problem) { problem.printStackTrace(); finish(client, problem); }
    }

    private void initialize(Minecraft client) throws Exception {
        require(client.getSingleplayerServer() != null && !client.getSingleplayerServer().isPublished()
                && client.getConnection().getConnection().isMemoryConnection(), "Unpublished in-process test world required");
        setEnabled(true);
        int[] expectedColors = {-16755456, -6710887, -11206656, -16737895};
        int[] expectedRadii = {10, 10, 10, 2};
        for (int i = 0; i < mappings.length; i++) {
            Item item = mappings[i].item;
            String key = keys[i];
            require(option(key + ".show").bool() && option(key + ".color").color() == expectedColors[i],
                    "Source visibility/color changed: " + key);
            require(ItemRadius.select(stack(item), ItemStack.EMPTY) == i && ItemRadius.select(null, stack(item)) == i,
                    "Main/offhand recognition failed: " + key);
            require(ItemRadius.radius(i) == expectedRadii[i] && Math.abs(option(key + ".opacity").number() - 85.0/255) < 1E-5,
                    "Source radius/fill not preserved: " + key);
            require(option(key + ".show").setValue(false), "Per-item visibility update failed");
            require(ItemRadius.select(stack(item), ItemStack.EMPTY) == -1, "Disabled preview remained visible: " + key);
            require(option(key + ".show").setValue(true), "Could not restore source item settings");
        }
        require(ItemRadius.select(null, null) == -1 && ItemRadius.select(ItemStack.EMPTY, ItemStack.EMPTY) == -1, "Empty/null hands");
        require(ItemRadius.select(new ItemStack(Items.ENDER_EYE), new ItemStack(Items.SUGAR)) == -1, "Lore mismatch accepted");
        require(ItemRadius.select(new ItemStack(Items.STONE), new ItemStack(Items.ENDER_PEARL)) == -1, "Unrelated stacks");
        require(ItemRadius.select(stack(Items.SUGAR), stack(Items.ENDER_EYE)) == 1
                && ItemRadius.select(stack(Items.FIRE_CHARGE), stack(Items.SUGAR)) == 2, "Main hand priority changed");
        checks.put("itemSelection", "four source radii/colors; both hands; lore; main hand priority; independent visibility");

        double x = client.player.getX(), y = client.player.getY(), z = client.player.getZ();
        groundY = y;
        double oldX = client.player.xo, oldY = client.player.yo, oldZ = client.player.zo;
        try {
            client.player.xo = x; client.player.yo = y; client.player.zo = z;
            client.player.setPos(x + 4, y + 2, z + 8);
            Vec3 center = ItemRadius.interpolatedCenter(client.player, .25f);
            require(center != null && Math.abs(center.x - (x + 1)) < 1e-6 && Math.abs(center.z - (z + 2)) < 1e-6,
                    "World-space center did not interpolate actual player positions");
            require(Math.abs(center.y - (y + .5)) < 1e-5, "Foot height did not follow camera interpolation");
            for (var item : new Item[]{Items.SUGAR, Items.ENDER_EYE}) {
                int selected = ItemRadius.select(stack(item), ItemStack.EMPTY);
                // Project onto the supplied renderer's horizontal player-relative plane.
                client.player.setPos(x + .35, y + 1.25, z - .1);
                for (float partial : new float[]{0f, .36f, .72f, 1f}) {
                    double px = x + .35 * partial, pz = z - .1 * partial;
                    Vec3 eye = new Vec3(px, y + 1.25 * partial + client.player.getEyeHeight(), pz);
                    Vec3 plane = ItemRadius.interpolatedCenter(client.player, partial).add(0, client.player.getBbHeight() - 1.4, 0);
                    Vec3[] points = ItemRadius.ring(plane, ItemRadius.radius(selected));
                    for (int i = 1; i <= 72; ++i) {
                        Vec3 point = points[i];
                        require(Math.abs(Math.hypot(point.x - px, point.z - pz) - 10) < 1e-7, "Airborne XZ drift");
                        checkProjected(point, eye, y + 1.25 * partial + client.player.getBbHeight() - 1.4, px, pz);
                    }
                }
            }
        } finally {
            client.player.setPos(x, y, z); client.player.xo = oldX; client.player.yo = oldY; client.player.zo = oldZ;
        }
        checks.put("interpolation", "camera XYZ at .25; both items at simulated jump heights 0/.45/.90/1.25, all 72 plane projections");

        var modules = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("RadiusVisualizer")).toList();
        require(modules.size() == 1, "Missing or duplicate RadiusVisualizer");
        var module = modules.getFirst();
        require(module.category().equals("Render") && module.label().get().equals("ItemRadius"), "Render → ItemRadius missing");
        var controls = DashModuleSettings.controls(module);
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.COLOR).count() == 8, "Independent colors missing");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.SLIDER).count() == 14, "Opacity/stroke sliders missing");
        require(controls.stream().noneMatch(c -> c.id().endsWith(".scale")), "Misleading scale slider on a fixed circle");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.TOGGLE).count() == 12, "Toggles missing");
        for (var control : controls) {
            if (control.id().equals("radius.detect")) continue;  // Momentary inventory scan.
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
        require(option("measure").setValue(true), "Failed to enable measurement");
        for (String key : keys) {
            require(option(key + ".opacity").setValue(.5) && option(key + ".thickness").setValue(3)
                    && option(key + ".color").setValue(0xffff00ff), "Render-test settings failed: " + key);
        }
        Properties legacy = new Properties();
        legacy.setProperty("radius.ender_eye.scale", "3");
        legacy.setProperty("radius.sugar.scale", ".1");
        require(ItemRadius.apply(legacy), "Could not read legacy profile");
        require(DashProfiles.manage(client, "save", "RadiusQA").contains("Збережено"), "Could not save ItemRadius");
        require(option("measure").setValue(false) && option("ender_eye.color").setValue(0xff123456), "Profile-change fixture failed");
        require(DashProfiles.manage(client, "load", "RadiusQA").contains("Завантажено"), "Could not load ItemRadius");
        require(option("ender_eye.color").color() == 0xffff00ff && ItemRadius.isEnabled() && option("measure").bool(),
                "Configs failed to restore item settings/module state");
        require(ItemRadius.radius(ItemRadius.select(stack(Items.ENDER_EYE), null)) == 10
                && ItemRadius.radius(ItemRadius.select(null, stack(Items.SUGAR))) == 10, "Legacy profile rescaled a fixed ring");
        checks.put("clickguiConfigs", "Render/ItemRadius only; " + controls.size() + " controls; keybind; legacy scales retained");
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        setEnabled(false);
        hold(client, Items.ENDER_EYE, null);
    }

    private static final String[] keys = {"ender_eye", "sugar", "fire_charge", "phantom_membrane"};
    private static final TrackedItem[] mappings = {TrackedItem.ENDER_EYE, TrackedItem.SUGAR, TrackedItem.FIRE_CHARGE, TrackedItem.BOZHA_AURA};

    private static DashModuleSettings.Control option(String key) {
        var controls = new java.util.ArrayList<DashModuleSettings.Control>();
        ItemRadius.controls(controls);
        return controls.stream().filter(c -> c.id().equals("radius." + key)).findFirst().orElseThrow();
    }
    private void setEnabled(boolean value) {
        if (ItemRadius.isEnabled() != value) ItemRadius.toggle();
        require(ItemRadius.isEnabled() == value, "Could not toggle ItemRadius");
    }
    private static ItemStack stack(Item item) {
        if (item == null) return ItemStack.EMPTY;
        ItemStack stack = new ItemStack(item);
        for (TrackedItem tracked : mappings) {
            if (tracked.item == item && tracked.text5 != null)
                stack.set(DataComponents.LORE, new ItemLore(List.of(Component.literal(tracked.text5))));
        }
        return stack;
    }
    private static void hold(Minecraft client, Item main, Item off) {
        client.player.setItemInHand(InteractionHand.MAIN_HAND, stack(main));
        client.player.setItemInHand(InteractionHand.OFF_HAND, stack(off));
    }
    private void verifyAssetReload(Minecraft client) throws Exception {
        require(DashRenderManager.ownsCurrentContext(client), "Wrong GL context");
        int[] names = {GL33C.GL_UNPACK_ROW_LENGTH, GL33C.GL_UNPACK_SKIP_PIXELS,
                       GL33C.GL_UNPACK_SKIP_ROWS, GL33C.GL_UNPACK_ALIGNMENT};
        int[] values = {13, 3, 4, 8};
        int[] before = new int[names.length];
        for (int i = 0; i < names.length; i++) before[i] = GL33C.glGetInteger(names[i]);
        int saved = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int probe = GL33C.glGenBuffers();
        try {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, probe);
            for (int i = 0; i < names.length; i++) GL33C.glPixelStorei(names[i], values[i]);
            Field atlas = DashIconManager.class.getDeclaredField("atlas");
            atlas.setAccessible(true);
            Object previous = atlas.get(null);
            var reload = DashRenderManager.class.getDeclaredMethod("reloadAssets");
            reload.setAccessible(true);
            reload.invoke(null);
            require(atlas.get(null) != null && atlas.get(null) != previous, "Icon atlas reload failed");
            require(GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING) == probe, "Unpack buffer lost");
            for (int i = 0; i < names.length; i++)
                require(GL33C.glGetInteger(names[i]) == values[i], "Pixel store not restored: " + names[i]);
            checks.put("reload", "unpack buffer + 4 pixel store parameters restored");
        } finally {
            GL33C.glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, saved);
            for (int i = 0; i < names.length; i++) GL33C.glPixelStorei(names[i], before[i]);
            GL33C.glDeleteBuffers(probe);
        }
    }
    private void enter(Minecraft client) throws Exception {
        switch (stage) {
            case MAIN -> { client.options.setCameraType(CameraType.FIRST_PERSON); setEnabled(true); client.options.fov().set(70); }
            case OFFHAND -> { client.options.setCameraType(CameraType.THIRD_PERSON_BACK); hold(client, null, Items.SUGAR); client.options.fov().set(90); }
            case ITEM_HIDDEN -> {
                require(option("sugar.show").setValue(false), "Sugar hide failed");
            }
            case EYE_OFF -> { hold(client, null, Items.ENDER_EYE); client.options.fov().set(100); }
            case SUGAR_MAIN -> {
                client.options.setCameraType(CameraType.FIRST_PERSON);
                require(option("sugar.show").setValue(true), "Sugar show failed");
                hold(client, Items.SUGAR, null); client.options.fov().set(55);
            }
            case SLAB -> {
                slab = client.player.blockPosition().east(10);
                require(client.level.getBlockState(slab).isAir(), "Slab fixture needs empty space");
                var server = client.getSingleplayerServer();
                server.execute(() -> server.overworld().setBlock(slab, Blocks.STONE_SLAB.defaultBlockState(), 3));
            }
            case PEARL -> {
                var server = client.getSingleplayerServer();
                server.execute(() -> server.overworld().setBlock(slab, Blocks.AIR.defaultBlockState(), 3));
                client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                hold(client, Items.ENDER_PEARL, null); client.options.fov().set(70);
            }
            case MEMBRANE -> {
                hold(client, Items.PHANTOM_MEMBRANE, null);
            }
            case GUI -> {
                verifyAssetReload(client);
                client.options.guiScale().set(1); client.resizeDisplay();
                var screen = new DashDashboardScreen(); client.setScreen(screen);
                require(!navigateToRadius(screen, "FT_HELPER"), "ItemRadius still listed under FT Helper");
                require(navigateToRadius(screen, "RENDER"), "ItemRadius missing from Render in actual GUI");
            }
            case DISABLED -> setEnabled(false);
            case RESIZED -> {
                hold(client, Items.ENDER_EYE, null); client.options.fov().set(80);
                setEnabled(true); GLFW.glfwSetWindowSize(client.getWindow().handle(), 1000, 600);
            }
            case PAUSE_DIALOG -> {
                Properties legacy = new Properties();
                legacy.setProperty("radius.ender_eye.scale", "1.25");
                require(ItemRadius.apply(legacy) && option("ender_eye.color").setValue(0xff52a7f9), "Restart fixture failed");
                hold(client, Items.SUGAR, null);
                PauseManager.pause(client);
                require(client.screen instanceof DashPauseScreen && SaveMode.isPaused(), "Missing Dash pause options");
            }
            case CONFIRM -> {
                press(client, "Remove DashClient");
                require(client.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen, "Missing removal confirmation");
            }
            case PAUSED -> {
                press(client, "Скасувати", "Отмена", "Cancel");
                require(client.screen instanceof DashPauseScreen && SaveMode.isPaused(), "Cancel lost pause state");
                press(client, "Готово", "Done");
                require(client.screen == null, "Pause dialog did not close");
                for (String command : new String[]{"resume", "save"}) {
                    require(ClientSendMessageEvents.ALLOW_COMMAND.invoker().allowSendCommandMessage(command)
                            && SaveMode.isPaused(), "Former command still intercepted by Dash: " + command);
                }
                require(!option("measure").setValue(false), "Paused radius accepted a setting change");
                checks.put("pauseUI", "Remove → Cancel → Done; save/resume allowed by callbacks, remained paused, no commands sent");
            }
            case RECONNECT -> hold(client, Items.SUGAR, null);
            default -> { }
        }
    }
    private static void press(Minecraft client, String... labels) {
        Button button = client.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.visible && b.active && Set.of(labels).contains(b.getMessage().getString())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing button " + String.join("/", labels)));
        button.onPress(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean navigateToRadius(DashDashboardScreen screen, String nav) throws Exception {
        var type = field(screen, "category").getClass();
        var navigate = DashDashboardScreen.class.getDeclaredMethod("navigate", type);
        navigate.setAccessible(true); navigate.invoke(screen, Enum.valueOf((Class) type, nav));
        for (Object row : (java.util.List<?>) field(screen, "results")) {
            var module = (DashClientClient.DashboardModule) field(row, "module");
            if (!module.id().equals("RadiusVisualizer")) continue;
            var select = DashDashboardScreen.class.getDeclaredMethod("select", row.getClass());
            select.setAccessible(true); select.invoke(screen, row);
            return true;
        }
        return false;
    }
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private void checkProjected(Vec3 rim, Vec3 camera, double surface, double px, double pz) {
        double fraction = (camera.y - surface) / (camera.y - rim.y);
        Vec3 hit = camera.lerp(rim, fraction);
        double groundRadius = Math.hypot(hit.x - px, hit.z - pz);
        require(Math.abs(groundRadius - 10) < .02, "Projected rim missed 10-block plane mark: " + groundRadius);
    }
    private void accept(Minecraft client, Shot received) {
        if (stage == Stage.GUI) {
            client.setScreen(null);
            client.options.guiScale().set(0); client.resizeDisplay();
        }
        if (stage == Stage.BASELINE) baseline = received.mask();
        Set<Integer> changed = new LinkedHashSet<>(received.mask()); changed.removeAll(baseline);
        pixels.put(received.name(), changed.size());
        switch (stage) {
            case MAIN, EYE_OFF, OFFHAND, SUGAR_MAIN, SLAB, MEMBRANE, RESIZED -> {
                require(changed.size() >= 20, "No colored world geometry in " + stage + ": " + changed.size());
                int expected = switch (stage) {
                    case MEMBRANE -> 3;
                    case SUGAR_MAIN, OFFHAND, SLAB -> 1;
                    default -> 0;
                };
                double target = stage == Stage.MEMBRANE ? 2 : 10;
                var m = received.measurement();
                require(m != null && m.item() == expected && m.vertices() == 72, "Missing actual emitted rim for " + stage);
                require(Math.abs(m.minimum() - target) < 1e-7 && Math.abs(m.maximum() - target) < 1e-7
                        && m.verticalError() < 1e-6, "World-space radius error: " + m);
                var camera = client.gameRenderer.getMainCamera();
                Vec3 player = client.player.position();
                if (expected != 3) {
                    double offset = client.player.getBbHeight() - 1.4;
                    require(m.center().distanceTo(player.add(0, offset, 0)) < 1e-6, "Camera displaced circle center: " + m);
                    if (stage == Stage.SLAB) require(client.level.getBlockState(slab).is(Blocks.STONE_SLAB), "Slab did not arrive");
                    Vec3[] axes = {m.south(), m.west(), m.north(), m.east()};
                    int[] dx = {0,-10,0,10}, dz = {10,0,-10,0};
                    for (int i=0; i<axes.length; i++) {
                        require(axes[i].distanceTo(player.add(dx[i], offset, dz[i])) < 1e-6, "Cardinal rim shifted: " + axes[i]);
                        checkProjected(axes[i], camera.position(), groundY + offset, player.x, player.z);
                    }
                    checks.put(received.name() + "View", client.options.getCameraType() + ", measured four 10-block axes and plane projections");
                } else {
                    require(m.center().distanceTo(player.add(0, client.player.getBbHeight() - 1.4, 0)) < 1e-5, "Membrane height changed");
                }
                checks.put(received.name() + "Geometry", "camera yaw=" + camera.yRot() + ", pitch=" + camera.xRot()
                        + ", FOV=" + client.options.fov().get() + ", " + m);
            }
            case ITEM_HIDDEN, PAUSED, DISABLED, PEARL, RECONNECT -> {
                require(changed.size() < 20 && received.measurement() == null, "Radius geometry remained visible in " + stage + ": " + changed.size());
                if (stage == Stage.RECONNECT) {
                    require(SaveMode.isPaused() && client.getConnection().getConnection().isMemoryConnection(), "Reconnect unexpectedly resumed Dash");
                    checks.put("reconnect", "actual private world reopened; Dash remained paused and no ring drawn");
                    finish(client, null); return;
                }
            }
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
        var measurement = ItemRadius.measurement();
        Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget(), image -> {
            try (image) {
                Path png = fixture().resolve("screenshots").resolve(name + ".png"); Files.createDirectories(png.getParent()); image.writeToFile(png);
                var frame = ImageIO.read(png.toFile()); Set<Integer> mask = new LinkedHashSet<>();
                for (int y = 64; y < frame.getHeight() - 64; y++) for (int x = 0; x < frame.getWidth(); x++) {
                    int rgb = frame.getRGB(x, y), r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                    if (r > 120 && b > 120 && r - g > 45 && b - g > 45) mask.add(y * frame.getWidth() + x);
                }
                smoke.shot = new Shot(name, mask, measurement);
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
    private record Shot(String name, Set<Integer> mask, ItemRadius.Measurement measurement) {}
}
