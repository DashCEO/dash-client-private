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
                    var s = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
                    require(!SaveMode.isPaused() && RadiusVisualizer.isEnabled() && RadiusVisualizer.isMeasuring(),
                            "Actual JVM restart did not restore the active module and measurement setting");
                    require(s.radiusScale() == 1.25 && s.color() == 0x8852a7f9
                            && RadiusVisualizer.preview(new ItemStack(Items.ENDER_EYE), ItemStack.EMPTY).radius() == 10,
                            "JVM restart changed a saved value or rescaled the fixed eye radius");
                    checks.put("actualRestart", "new JVM active, radius enabled, diagnostics restored, scale=1.25 saved, eye=10");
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
        require(RadiusVisualizer.preview(new ItemStack(Items.ENDER_PEARL), new ItemStack(Items.ENDER_PEARL)) == null, "Ender Pearl confused with Ender Eye");
        require(RadiusVisualizer.preview(new ItemStack(Items.SUGAR), new ItemStack(Items.ENDER_EYE)).kind() == ItemKind.ENDER_EYE,
                "Original cross-hand item priority changed");
        require(RadiusVisualizer.preview(new ItemStack(Items.FIRE_CHARGE), new ItemStack(Items.SUGAR)).kind() == ItemKind.SUGAR,
                "Source sugar/fire-charge priority changed");
        checks.put("itemSelection", "four source radii/colors; both hands; null/empty/unrelated; source priority; independent visibility");

        double x = client.player.getX(), y = client.player.getY(), z = client.player.getZ();
        groundY = y;
        double oldX = client.player.xo, oldY = client.player.yo, oldZ = client.player.zo;
        try {
            client.player.xo = x; client.player.yo = y; client.player.zo = z;
            client.player.setPos(x + 4, y + 2, z + 8);
            Vec3 center = RadiusVisualizer.interpolatedCenter(client.player, .25f);
            require(center != null && Math.abs(center.x - (x + 1)) < 1e-6 && Math.abs(center.z - (z + 2)) < 1e-6,
                    "World-space center did not interpolate actual player positions");
            require(Math.abs(center.y - (y + .5)) < 1e-5, "Foot height did not follow camera interpolation");
            for (var item : new Item[]{Items.SUGAR, Items.ENDER_EYE}) {
                var selected = RadiusVisualizer.preview(new ItemStack(item), ItemStack.EMPTY);
                // Exercise production vertices against the independent physical flat floor
                // while rising and falling, including a fractional horizontal displacement.
                client.player.setPos(x + .35, y + 1.25, z - .1);
                for (float partial : new float[]{0f, .36f, .72f, 1f}) {
                    double px = x + .35 * partial, pz = z - .1 * partial;
                    Vec3 eye = new Vec3(px, y + 1.25 * partial + client.player.getEyeHeight(), pz);
                    Vec3[] points = RadiusVisualizer.ring(client.level, client.player, partial, selected);
                    for (int i = 1; i <= 360; ++i) {
                        Vec3 point = points[i];
                        require(Math.abs(Math.hypot(point.x - px, point.z - pz) - 10) < 1e-7, "Airborne XZ drift");
                        checkProjected(point, eye, y, px, pz);
                    }
                }
            }
        } finally {
            client.player.setPos(x, y, z); client.player.xo = oldX; client.player.yo = oldY; client.player.zo = oldZ;
        }
        checks.put("interpolation", "camera XYZ at .25; both items on actual flat floor at simulated jump heights 0/.45/.90/1.25, all 360 ground projections");

        var modules = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("RadiusVisualizer")).toList();
        require(modules.size() == 1, "Missing or duplicate RadiusVisualizer");
        var module = modules.getFirst();
        require(module.category().equals("FT Helper") && module.label().get().equals("Radius"), "FT Helper → Radius missing");
        var controls = DashModuleSettings.controls(module);
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.COLOR).count() == 4, "Four independent item colors were not exposed");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.SLIDER).count() == 10, "Independent scale/opacity/thickness controls are missing");
        require(controls.stream().noneMatch(c -> Set.of("radius.ender_eye.scale", "radius.sugar.scale").contains(c.id())), "Misleading scale slider on a fixed circle");
        require(controls.stream().filter(c -> c.kind() == DashModuleSettings.Kind.TOGGLE).count() == 6, "Master/diagnostic/per-item toggles are missing");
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
        require(RadiusVisualizer.setMeasuring(true), "Failed to enable measurement");
        for (ItemKind kind : ItemKind.values()) {
            require(RadiusVisualizer.update(kind, new ItemSettings(true, kind == ItemKind.SUGAR ? .1 : 3, .5, 3, 0xffff00ff)), "Render-test settings failed: " + kind);
        }
        var original = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
        require(DashProfiles.manage(client, "save", "RadiusQA").contains("Збережено"), "Existing Configs could not save RadiusVisualizer");
        require(RadiusVisualizer.setMeasuring(false), "Failed to turn off measurement");
        require(RadiusVisualizer.update(ItemKind.ENDER_EYE, new ItemSettings(false, 1.5, .7, 2, 0xff123456)), "Profile-change fixture failed");
        require(DashProfiles.manage(client, "load", "RadiusQA").contains("Завантажено"), "Existing Configs could not load RadiusVisualizer");
        require(RadiusVisualizer.settings(ItemKind.ENDER_EYE).equals(original) && RadiusVisualizer.isEnabled() && RadiusVisualizer.isMeasuring(), "Configs failed to restore item settings/module state");
        require(RadiusVisualizer.preview(new ItemStack(Items.FIRE_CHARGE), null).radius() == 30, "Fire Charge scaling was lost");
        require(RadiusVisualizer.preview(new ItemStack(Items.ENDER_EYE), null).radius() == 10
                && RadiusVisualizer.preview(null, new ItemStack(Items.SUGAR)).radius() == 10, "Legacy profile rescaled a fixed ring");
        checks.put("clickguiConfigs", "FT Helper/Radius only; " + controls.size() + " interactive settings; keybind; Configs eye scale=3, sugar=.1; both=10");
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
            case MAIN -> { client.options.setCameraType(CameraType.FIRST_PERSON); RadiusVisualizer.setEnabled(true); client.options.fov().set(70); }
            case OFFHAND -> { client.options.setCameraType(CameraType.THIRD_PERSON_BACK); hold(client, null, Items.SUGAR); client.options.fov().set(90); }
            case ITEM_HIDDEN -> {
                var s = RadiusVisualizer.settings(ItemKind.SUGAR);
                require(RadiusVisualizer.update(ItemKind.SUGAR, new ItemSettings(false, s.radiusScale(), s.fillOpacity(), s.outlineThickness(), s.color())), "Sugar hide failed");
            }
            case EYE_OFF -> { hold(client, null, Items.ENDER_EYE); client.options.fov().set(100); }
            case SUGAR_MAIN -> {
                client.options.setCameraType(CameraType.FIRST_PERSON);
                var s = RadiusVisualizer.settings(ItemKind.SUGAR);
                require(RadiusVisualizer.update(ItemKind.SUGAR, new ItemSettings(true, s.radiusScale(), s.fillOpacity(), s.outlineThickness(), s.color())), "Sugar show failed");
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
                var s = RadiusVisualizer.settings(ItemKind.PHANTOM_MEMBRANE);
                require(RadiusVisualizer.update(ItemKind.PHANTOM_MEMBRANE, new ItemSettings(true, .75, s.fillOpacity(), s.outlineThickness(), s.color())), "Membrane render scale failed");
            }
            case GUI -> {
                verifyAssetReload(client);
                client.options.guiScale().set(1); client.resizeDisplay();
                var screen = new DashDashboardScreen(); client.setScreen(screen);
                require(!navigateToRadius(screen, "RENDER"), "Radius still listed in Render");
                require(navigateToRadius(screen, "FT_HELPER"), "Radius missing from FT Helper in actual GUI");
            }
            case DISABLED -> RadiusVisualizer.setEnabled(false);
            case RESIZED -> {
                hold(client, Items.ENDER_EYE, null); client.options.fov().set(80);
                RadiusVisualizer.setEnabled(true); GLFW.glfwSetWindowSize(client.getWindow().handle(), 1000, 600);
            }
            case PAUSE_DIALOG -> {
                var s = RadiusVisualizer.settings(ItemKind.ENDER_EYE);
                require(RadiusVisualizer.update(ItemKind.ENDER_EYE, new ItemSettings(true, 1.25, s.fillOpacity(), s.outlineThickness(), 0xff52a7f9)), "Restart fixture values could not be persisted");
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
                require(!RadiusVisualizer.setEnabled(true), "Paused radius accepted a module toggle");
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
        require(Math.abs(groundRadius - 10) < .02, "Projected rim missed 10-block ground mark: " + groundRadius);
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
                ItemKind expected = switch (stage) {
                    case MEMBRANE -> ItemKind.PHANTOM_MEMBRANE;
                    case SUGAR_MAIN, OFFHAND, SLAB -> ItemKind.SUGAR;
                    default -> ItemKind.ENDER_EYE;
                };
                double target = stage == Stage.MEMBRANE ? 1.5 : 10;
                var m = received.measurement();
                require(m != null && m.kind() == expected && m.vertices() == 360, "Missing actual emitted rim for " + stage);
                require(Math.abs(m.minimum() - target) < 1e-7 && Math.abs(m.maximum() - target) < 1e-7
                        && Math.abs(m.verticalError() - (stage == Stage.SLAB ? .5 : 0)) < 1e-6, "World-space radius error: " + m);
                var camera = client.gameRenderer.getMainCamera();
                Vec3 player = client.player.position();
                if (expected.fixedRadius()) {
                    require(m.center().distanceTo(player.add(0, .001, 0)) < 1e-6, "Camera displaced ground center: " + m);
                    if (stage == Stage.SLAB) require(client.level.getBlockState(slab).is(Blocks.STONE_SLAB), "Slab did not arrive");
                    Vec3[] axes = {m.south(), m.west(), m.north(), m.east()};
                    int[] dx = {0,-10,0,10}, dz = {10,0,-10,0};
                    for (int i=0; i<axes.length; i++) {
                        double rise = stage == Stage.SLAB && i == 3 ? .5 : 0;
                        require(axes[i].distanceTo(player.add(dx[i], rise + .001, dz[i])) < 1e-6, "Cardinal rim shifted: " + axes[i]);
                        checkProjected(axes[i], camera.position(), groundY + rise, player.x, player.z);
                    }
                    checks.put(received.name() + "View", client.options.getCameraType() + ", measured four 10-block axes and ground projections");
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
        var measurement = RadiusVisualizer.measurement();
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
    private record Shot(String name, Set<Integer> mask, RadiusVisualizer.Measurement measurement) {}
}
