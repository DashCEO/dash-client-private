package com.dash.client.client;

import com.dash.client.client.helper.FTHelper;
import com.dash.client.client.helper.HelperConfig;
import com.dash.client.client.helper.ItemDetector;
import com.dash.client.client.helper.ItemRegistry;
import com.dash.client.client.helper.RadiusVisualizer;
import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundCooldownPacket;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;

/** Separate test mod. Only a newly created unpublished flat world and private config directory are used. */
public final class HelperClientSmoke implements ClientModInitializer {
    private enum Stage { BASELINE, BOX, CIRCLE, UNKNOWN, CONFIG, GUI, COOLDOWN, CAPTURE, DISABLED, PAUSE, DISCONNECT }
    private static HelperClientSmoke instance;
    private final Map<String, String> checks = new LinkedHashMap<>();
    private final Map<String, Integer> pixels = new LinkedHashMap<>();
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
    private boolean requested, initialized, done, entered, captureQueued;
    private int readyTicks, ticks, assertions;
    private Stage stage = Stage.BASELINE;
    private Set<Integer> baseline;
    private String pendingCapture;
    private volatile Shot shot;
    private volatile Throwable failure;

    @Override public void onInitializeClient() {
        require(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().equals(fixture().resolve("run").toAbsolutePath().normalize()), "Private fixture required");
        instance = this;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (done) return;
        try {
            require(System.nanoTime() < deadline, "Timed out waiting for helper fixture");
            if (failure != null) throw new IllegalStateException("Frame capture failed", failure);
            if (!requested && client.screen instanceof AccessibilityOnboardingScreen) {
                client.options.onboardingAccessibilityFinished(); client.setScreen(new TitleScreen());
            }
            if (!requested && client.screen instanceof TitleScreen && client.getOverlay() == null) {
                requested = true;
                client.options.pauseOnLostFocus = false; client.options.hideGui = false;
                client.getTutorial().setStep(TutorialSteps.NONE);
                client.createWorldOpenFlows().createFreshLevel("helper-" + System.nanoTime(),
                        new LevelSettings("Dash helper isolated test", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(20261212L, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
                return;
            }
            if (stage == Stage.DISCONNECT && initialized) {
                if (!entered) { entered = true; client.getConnection().getConnection().disconnect(Component.literal("Isolated helper test finished")); }
                if (FTHelper.lines().isEmpty()) {
                    require(FTHelper.lines().isEmpty(), "Disconnect left helper session data");
                    checks.put("disconnect", "real world disconnected; helper cleared"); finish(client, null);
                }
                return;
            }
            if (client.player == null || client.level == null || client.getOverlay() != null) return;
            if (client.screen != null && stage != Stage.GUI && stage != Stage.PAUSE) return;
            if (!initialized) {
                if (!client.player.onGround() || ++readyTicks < 30) return;
                initialize(client); initialized = true;
            }
            client.player.setYRot(0); client.player.yRotO = 0;
            client.player.setXRot(35); client.player.xRotO = 35;
            if (!entered) { entered = true; ticks = 0; captureQueued = false; enter(client); }
            if (shot != null) { Shot received = shot; shot = null; accept(client, received); return; }
            ticks++;
            switch (stage) {
                case BASELINE -> {
                    if (ticks == 8) {
                        require(FTHelper.mainHand().kind() == ItemRegistry.Kind.TRAP, "Actual held stack was not recognized");
                        require(!FTHelper.lines().isEmpty(), "Actual HUD data is empty");
                        checks.put("recognition", "custom name + Lore; actual client stack recognized");
                    }
                    captureAfter(18, "baseline");
                }
                case BOX -> captureAfter(18, "box");
                case CIRCLE -> captureAfter(18, "circle");
                case UNKNOWN -> {
                    if (ticks == 8) require(FTHelper.lines().stream().anyMatch(s -> s.contains("невідома") || s.contains("неизвестна") || s.contains("Unknown zone")), "Unknown geometry was not reported");
                    captureAfter(18, "unknown");
                }
                case CONFIG -> {
                    if (ticks == 20) {
                        require(HelperConfig.decode(Files.readString(HelperConfig.file())).equals(HelperConfig.get()), "Saved config differs from live values");
                        HelperConfig.loadAsync();
                    }
                    if (ticks >= 30) {
                        require(HelperConfig.get().trap().geometryKnown(), "Config reload lost verified geometry");
                        require(DashProfiles.manage(client, "save", "HelperQA").contains("Збережено"), "Existing profile save failed");
                        HelperConfig.set("hudScale", 1.2);
                        require(DashProfiles.manage(client, "load", "HelperQA").contains("Завантажено"), "Existing profile load failed");
                        require(HelperConfig.get().hudScale() == 1, "Existing profile did not restore helper settings");
                        checks.put("persistence", "disk reload and existing Configs save/load passed"); next(Stage.GUI);
                    }
                }
                case GUI -> captureAfter(20, "clickgui");
                case COOLDOWN -> {
                    if (ticks >= 10) {
                        require(client.player.getCooldowns().isOnCooldown(client.player.getMainHandItem()), "Integrated server cooldown packet did not apply");
                        require(FTHelper.lines().stream().anyMatch(s -> s.endsWith(" s")), "Actual packet mixin did not produce the timer HUD");
                        checks.put("cooldownPacket", "integrated server sent real cooldown packet; vanilla cooldown and helper timer observed");
                        captureAfter(10, "cooldown");
                    }
                }
                case CAPTURE -> {
                    if (ticks >= 15) {
                        var radiiField = FTHelper.class.getDeclaredField("RADII"); radiiField.setAccessible(true);
                        require(((RadiusVisualizer) radiiField.get(null)).captured(), "New four-sided enclosure was not confirmed");
                        checks.put("capture", "manual use followed by newly synchronized enclosing walls and visible player inside");
                        captureAfter(15, "captured");
                    }
                }
                case PAUSE -> {
                    if (ticks < 6) return;
                    if (ticks == 6) {
                        require(!FTHelper.lines().isEmpty(), "Helper was not enabled before pause");
                        PauseManager.pause(client);
                        require(client.screen instanceof DashPauseScreen, "Pause options unavailable");
                        Path mailbox = fixture().resolve("run/.dash-loader");
                        require(!Files.exists(mailbox.resolve("control.json")) && !Files.exists(mailbox.resolve("remove.json")),
                                "Unmanaged fixture required to test removal refusal");
                        press(client, "Remove DashClient");
                        press(client, "Видалити", "Удалить", "Remove");
                        for (String alias : List.of("save", "resume")) {
                            require(ClientSendMessageEvents.ALLOW_COMMAND.invoker().allowSendCommandMessage(alias),
                                    "Dash still intercepts /" + alias);
                        }
                    }
                    require(SaveMode.isPaused() && client.getConnection().getConnection().isConnected(), "Pause disconnected the test world");
                    require(FTHelper.lines().isEmpty(), "Pause left helper HUD/session data");
                    if (client.screen instanceof DashPauseScreen screen) {
                        if (field(screen, "status").toString().equals("WRITING") && ticks < 100) return;
                        require(field(screen, "status").toString().equals("FAILED"), "Unmanaged removal was not refused");
                        require(!Files.exists(fixture().resolve("run/.dash-loader/remove.json")), "Unmanaged removal was queued");
                        checks.put("unmanagedRemoval", "real Remove and confirmation widgets; refusal shown, queue absent");
                        screen.onClose();
                    }
                    require(checks.containsKey("unmanagedRemoval"), "Removal dialog unexpectedly closed");
                    checks.put("pause", "local world connected; helper cleared; both commands pass through");
                    captureAfter(18, "paused");
                }
                case DISABLED -> {
                    require(!FTHelper.isEnabled() && FTHelper.lines().isEmpty(), "Disable left active helper data");
                    if (ticks >= 8) {
                        require(client.getWindow().getWidth() == 1000 && client.getWindow().getHeight() == 600, "Actual test window did not resize");
                        checks.put("resize", "rendered 1000x600 after 1280x720");
                        checks.put("disabled", "HUD and session cleared"); FTHelper.toggle(); next(Stage.PAUSE);
                    }
                }
                default -> { }
            }
        } catch (Throwable problem) { problem.printStackTrace(); finish(client, problem); }
    }

    private void initialize(Minecraft client) {
        require(client.getSingleplayerServer() != null && !client.getSingleplayerServer().isPublished()
                && client.getConnection().getConnection().isMemoryConnection(), "Unpublished local world required");
        HelperConfig.apply(HelperConfig.defaults(false));
        ItemStack trap = new ItemStack(Items.TRIPWIRE_HOOK);
        trap.set(DataComponents.CUSTOM_NAME, Component.literal("QA Trap"));
        trap.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Controlled helper test fixture"))));
        ItemRegistry.register(new ItemRegistry.Rule("qa-trap", ItemRegistry.Kind.TRAP, "minecraft:tripwire_hook", List.of("QA Trap"),
                List.of("Controlled helper test fixture"), "", "", Double.NaN, Double.NaN, "Local test fixture; not FunTime data", List.of(), Set.of()));
        client.player.getInventory().setItem(client.player.getInventory().getSelectedSlot(), trap);
        require(ItemDetector.inspect(trap).recognized(), "Registered local rule did not match its real ItemStack");
        HelperConfig.set("trap.source", "Local controlled test; not FunTime geometry");
        HelperConfig.set("trap.anchor", "PLAYER"); HelperConfig.set("trap.shape", "BOX");
        HelperConfig.set("trap.width", 5); HelperConfig.set("trap.depth", 5); HelperConfig.set("trap.height", 3);
        HelperConfig.set("trap.radius", 4); HelperConfig.set("color", 0xffff00ff); HelperConfig.set("opacity", .3);
        HelperConfig.set("radius", false); HelperConfig.set("enabled", true);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        var helper = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("FTHelper")).findFirst().orElseThrow();
        var controls = DashModuleSettings.controls(helper);
        require(controls.size() >= 30, "Helper settings were not connected to ClickGUI");
        var radius = controls.stream().filter(c -> c.id().equals("helper.radius")).findFirst().orElseThrow();
        require(radius.setValue(true) && HelperConfig.get().radius(), "ClickGUI control did not change real state");
        require(radius.setValue(false) && !HelperConfig.get().radius(), "ClickGUI control did not restore real state");
        require(DashModuleBindings.bindingFor("FTHelper").getName().equals("key.dash-client.module.trap_preview"), "Legacy keybind identity was lost");
        checks.put("clickguiControls", controls.size() + " real controls and preserved keybind");
    }

    private void enter(Minecraft client) throws Exception {
        switch (stage) {
            case BOX -> HelperConfig.set("radius", true);
            case CIRCLE -> HelperConfig.set("trap.shape", "CIRCLE");
            case UNKNOWN -> { HelperConfig.set("trap.source", ""); HelperConfig.set("trap.anchor", "UNKNOWN"); }
            case CONFIG -> {
                HelperConfig.set("trap.source", "Local controlled test; not FunTime geometry");
                HelperConfig.set("trap.anchor", "PLAYER"); HelperConfig.set("trap.shape", "BOX");
            }
            case GUI -> {
                var screen = new DashDashboardScreen(); client.setScreen(screen);
                ((EditBox) field(screen, "search")).setValue("FTHelper");
                Field popup = DashDashboardScreen.class.getDeclaredField("popup"); popup.setAccessible(true);
                @SuppressWarnings({"unchecked", "rawtypes"}) Object none = Enum.valueOf((Class) popup.getType(), "NONE");
                popup.set(screen, none);
            }
            case COOLDOWN -> {
                client.setScreen(null);
                var group = client.player.getCooldowns().getCooldownGroup(client.player.getMainHandItem());
                var id = client.player.getUUID();
                client.getSingleplayerServer().execute(() -> {
                    var serverPlayer = client.getSingleplayerServer().getPlayerList().getPlayer(id);
                    if (serverPlayer != null) serverPlayer.connection.send(new ClientboundCooldownPacket(group, 100));
                });
            }
            case CAPTURE -> {
                var opponent = new RemotePlayer(client.level, new GameProfile(UUID.fromString("8f770980-0010-4062-a465-672402474301"), "HelperFixture"));
                opponent.setPos(client.player.getX() + .7, client.player.getY(), client.player.getZ() + .7);
                client.level.addEntity(opponent);
                require(client.player.hasLineOfSight(opponent), "Fixture player must be visible before any walls form");
                UseItemCallback.EVENT.invoker().interact(client.player, client.level, InteractionHand.MAIN_HAND);
                BlockPos center = client.player.blockPosition();
                var dimension = client.level.dimension();
                client.getSingleplayerServer().execute(() -> {
                    var world = client.getSingleplayerServer().getLevel(dimension);
                    for (int dy = 0; dy < 2; dy++) for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
                        if (Math.abs(x) == 2 || Math.abs(z) == 2) world.setBlock(center.offset(x, dy, z), Blocks.OBSIDIAN.defaultBlockState(), 3);
                    }
                });
            }
            case DISABLED -> { FTHelper.toggle(); GLFW.glfwSetWindowSize(client.getWindow().handle(), 1000, 600); }
            default -> { }
        }
    }

    private static void press(Minecraft client, String... labels) {
        var names = Set.of(labels);
        Button button = client.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.visible && b.active && names.contains(b.getMessage().getString())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing button " + labels[0]));
        button.onPress(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
    }

    private static Object field(Object target, String name) throws Exception {
        var field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }

    private void captureAfter(int delay, String name) {
        if (!captureQueued && ticks >= delay) { captureQueued = true; pendingCapture = name; }
    }

    private void accept(Minecraft client, Shot received) {
        if (stage == Stage.GUI) client.setScreen(null);
        if (stage == Stage.BASELINE) baseline = received.pixels();
        Set<Integer> changed = new LinkedHashSet<>(received.pixels()); changed.removeAll(baseline);
        pixels.put(received.name(), changed.size());
        if (stage == Stage.BOX || stage == Stage.CIRCLE) {
            require(changed.size() >= 25, "No actual colored world geometry in " + stage + ": " + changed.size());
        }
        if (stage == Stage.UNKNOWN || stage == Stage.PAUSE) require(changed.size() < 25, "World geometry remained visible in " + stage);
        if (stage == Stage.CAPTURE) require(received.green() >= 20, "Confirmed enclosure did not render green");
        LogUtils.getLogger().info("DASH_HELPER_TEST screenshot={} changed_magenta_pixels={}", received.name(), changed.size());
        next(Stage.values()[stage.ordinal() + 1]);
    }

    private void next(Stage next) { stage = next; entered = false; ticks = 0; captureQueued = false; }

    public static void frameRendered() {
        var smoke = instance;
        if (smoke == null || smoke.done || smoke.pendingCapture == null) return;
        String name = smoke.pendingCapture; smoke.pendingCapture = null;
        Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget(), image -> {
            try (image) {
                Path png = fixture().resolve("screenshots").resolve(name + ".png"); Files.createDirectories(png.getParent()); image.writeToFile(png);
                var frame = ImageIO.read(png.toFile()); Set<Integer> mask = new LinkedHashSet<>(); int green = 0;
                for (int y = frame.getHeight() / 3; y < frame.getHeight() * 5 / 6; y++) {
                    for (int x = frame.getWidth() / 3; x < frame.getWidth() * 5 / 6; x++) {
                        int rgb = frame.getRGB(x, y), r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                        if (r > 130 && b > 130 && r - g > 50 && b - g > 50) mask.add(y * frame.getWidth() + x);
                        if (g > 190 && b > 100 && g - r > 70) green++;
                    }
                }
                smoke.shot = new Shot(name, mask, green);
            } catch (Throwable problem) { smoke.failure = problem; }
        });
    }

    private void finish(Minecraft client, Throwable problem) {
        if (done) return; done = true;
        try { Files.writeString(fixture().resolve("result.txt"), "success=" + (problem == null) + "\nassertions=" + assertions
                + "\nchecks=" + checks + "\nchangedPixels=" + pixels + "\nfailure=" + problem + "\n"); }
        catch (Exception writeProblem) { writeProblem.printStackTrace(); }
        client.stop();
    }

    private void require(boolean condition, String problem) { assertions++; if (!condition) throw new AssertionError(problem); }
    private static Path fixture() { return Path.of(System.getProperty("dash.helper.fixture.dir")); }
    private record Shot(String name, Set<Integer> pixels, int green) {}
}
