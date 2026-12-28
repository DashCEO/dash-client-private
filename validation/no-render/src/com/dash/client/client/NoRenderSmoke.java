package com.dash.client.client;

import static com.dash.client.client.NoRender.Effect.*;

import com.dash.client.client.NoRender.Effect;
import com.dash.client.client.render.ShaderPackDefaults;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.Difficulty;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

/** Test source set only. Uses the integrated server in a fresh, disposable world. */
public final class NoRenderSmoke implements ClientModInitializer {
    private record Case(String name, Set<Effect> active, Set<Effect> selected,
                        boolean enabled, int sky, boolean inventory) {
        boolean visible(Effect e) { return active.contains(e) && !(enabled && selected.contains(e)); }
    }

    private record Stats(double walk, double damage, double attackSpeed, float mining) {
        static Stats read(Player p) {
            return new Stats(p.getAttributeValue(Attributes.MOVEMENT_SPEED),
                    p.getAttributeValue(Attributes.ATTACK_DAMAGE),
                    p.getAttributeValue(Attributes.ATTACK_SPEED),
                    p.getDestroySpeed(Blocks.STONE.defaultBlockState()));
        }
    }

    private static final Map<Effect, Holder<MobEffect>> TYPES = Map.of(
            DARKNESS, MobEffects.DARKNESS, SLOWNESS, MobEffects.SLOWNESS, NAUSEA, MobEffects.NAUSEA,
            BLINDNESS, MobEffects.BLINDNESS, MINING_FATIGUE, MobEffects.MINING_FATIGUE,
            WEAKNESS, MobEffects.WEAKNESS, WITHER, MobEffects.WITHER);
    private static final Set<String> sprites = new HashSet<>();
    private static final boolean PACK = Boolean.getBoolean("dash.noRender.iris");
    private static final String[] UNIFORMS = {"darknessFactor", "blindness", "maxBlindnessDarkness", "darknessLightFactor"};
    private static final float[] minimum = new float[UNIFORMS.length], maximum = new float[UNIFORMS.length];
    private static boolean sampling;
    public static float fogEnd;
    public static float shaderViewScale;
    private final List<Case> tests = new ArrayList<>();
    private final Map<Effect, MobEffectInstance> active = new EnumMap<>(Effect.class);
    private final Map<Effect, DashModuleSettings.Control> controls = new EnumMap<>(Effect.class);
    private final long deadline = System.nanoTime() + 210_000_000_000L;
    private final AtomicInteger captures = new AtomicInteger();
    private DashClientClient.DashboardModule module;
    private Stats stats;
    private CompletableFuture<?> server;
    private int index, ticks, frames, settle;
    private boolean created, done;

    public static void draw(String path) {
        if (path.startsWith("mob_effect/") || path.startsWith("hud/heart/") || path.equals("nauseaOverlay")
                || path.equals("guardian") || path.equals("distortion"))
            sprites.add(path);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("NO_RENDER FAIL " + reason);
    }

    // Observe the actual GL values after Iris uploads each pass, including Complementary's derived maximum.
    public static void sampleShader() {
        if (!sampling) return;
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == 0) return;
        for (int i = 0; i < UNIFORMS.length; ++i) {
            int location = GL20.glGetUniformLocation(program, UNIFORMS[i]);
            if (location < 0) continue;
            float value = GL20.glGetUniformf(program, location);
            minimum[i] = Math.min(minimum[i], value);
            maximum[i] = Math.max(maximum[i], value);
        }
    }

    private static void verifyShader(Case test) {
        boolean dark = test.visible(DARKNESS), blind = test.visible(BLINDNESS);
        boolean[] visible = {dark, blind, dark || blind, dark};
        System.out.println("NO_RENDER GL " + test.name + " min=" + Arrays.toString(minimum)
                + " max=" + Arrays.toString(maximum) + " view=" + shaderViewScale);
        check(test.visible(NAUSEA) ? shaderViewScale > 1.001f : Math.abs(shaderViewScale - 1) < .001f,
                test.name + " Iris nausea scale " + shaderViewScale);
        for (int i = 0; i < UNIFORMS.length; ++i) {
            String label = test.name + " " + UNIFORMS[i];
            check(minimum[i] >= 0 && minimum[i] <= maximum[i] && maximum[i] <= 1, label + " missing or invalid");
            if (!visible[i]) check(maximum[i] == 0, label + " leaked");
            else if (i != 3) check(minimum[i] > .95f, label + " suppressed");
        }
        // The light pulse genuinely reaches zero for half its period. The first case spans a full period.
        if (test.name.equals("DARKNESS_BEFORE")) check(maximum[3] > .1f, "Missing unfiltered darkness pulse");
    }

    @Override public void onInitializeClient() {
        Path fixture = Path.of(System.getProperty("dash.noRender.test")).toAbsolutePath().normalize();
        check(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().equals(fixture), "Wrong directory");
        System.out.println("NO_RENDER fixture " + fixture);
        for (Effect e : Effect.values()) {
            tests.add(new Case(e + "_BEFORE", Set.of(e), Set.of(), true, 0, false));
            tests.add(new Case(e + "_HIDDEN", Set.of(e), Set.of(e), true, 0, false));
            tests.add(new Case(e + "_RESTORED", Set.of(e), Set.of(), true, 0, false));
        }
        var all = EnumSet.allOf(Effect.class);
        var some = EnumSet.of(DARKNESS, SLOWNESS, NAUSEA, WITHER);
        tests.add(new Case("POISON_CONTROL", Set.of(WITHER, WEAKNESS), Set.of(WITHER), true, 0, false));
        tests.add(new Case("MIXED", all, some, true, 0, false));
        tests.add(new Case("BLINDNESS_ONLY_HIDDEN", all, Set.of(BLINDNESS), true, 0, false));
        tests.add(new Case("ALL_HIDDEN", all, all, true, 0, false));
        tests.add(new Case("INVENTORY_MIXED", all, some, true, 0, true));
        tests.add(new Case("INVENTORY_OFF", all, some, false, 0, true));
        tests.add(new Case("SUNRISE", all, all, true, 4, false));
        tests.add(new Case("MIDNIGHT", all, all, true, 5, false));
        tests.add(new Case("MASTER_OFF", all, all, false, 5, false));
        tests.add(new Case("RESTORE_SKY", all, all, true, 0, false));
        WorldRenderEvents.AFTER_ENTITIES.register(context -> frames++);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft c) {
        if (done) return;
        check(System.nanoTime() < deadline, "Timeout in case " + index);
        if (!created && c.getOverlay() == null) {
            created = true;
            c.options.pauseOnLostFocus = false;
            c.options.enableVsync().set(false);
            c.options.framerateLimit().set(90);
            c.getFramerateLimitTracker().setFramerateLimit(90);
            c.options.guiScale().set(2);
            c.options.renderDistance().set(8);
            c.options.simulationDistance().set(5);
            c.options.darknessEffectScale().set(1.0);
            c.options.screenEffectScale().set(.5);
            c.options.setCameraType(CameraType.FIRST_PERSON);
            c.resizeDisplay();
            c.getTutorial().setStep(TutorialSteps.NONE);
            String world = "no-render-" + System.nanoTime();
            c.createWorldOpenFlows().createFreshLevel(world,
                    new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL, true,
                            new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(20261222L, false, false), WorldPresets::createFlatWorldDimensions,
                    c.screen == null ? new TitleScreen() : c.screen);
            return;
        }
        if (c.getSingleplayerServer() == null || c.level == null || c.player == null || c.getOverlay() != null) return;
        if (module == null) {
            if (!c.player.onGround()) return;
            check(!c.getSingleplayerServer().isPublished() && c.getConnection() != null
                    && c.getConnection().getConnection().isMemoryConnection(), "Expected private integrated world");
            c.setScreen(null);
            c.options.hideGui = false;
            checkControls();
        }
        c.player.setYRot(-90); c.player.yRotO = -90;
        c.player.setXRot(0); c.player.xRotO = 0;
        if (index == tests.size()) {
            if (++ticks == 16) capture(c, "CLICKGUI");
            if (ticks > 20 && captures.get() == 0) {
                done = true;
                System.out.println("NO_RENDER SUCCESS cases=" + tests.size());
                c.stop();
            }
            return;
        }
        Case test = tests.get(index);
        if (ticks == 0) enter(c, test);
        ticks++;
        if (server != null) {
            if (!server.isDone()) return;
            server.join();
            if (!c.player.hasEffect(MobEffects.RESISTANCE)) return;
            for (var e : Effect.values()) {
                if (test.active.contains(e) != c.player.hasEffect(TYPES.get(e))) return;
            }
            server = null;
            ticks = 1;
        }
        if (ticks == settle - 5 && test.name.startsWith("MINING_FATIGUE_")) {
            var p = c.player;
            check(c.particleEngine.createParticle(ParticleTypes.ELDER_GUARDIAN,
                    p.getX() + 1, p.getEyeY(), p.getZ(), 0, 0, 0) != null, "Guardian particle missing");
        }
        if (ticks < settle) return;
        if (ticks == settle) {
            sprites.clear();
            frames = 0;
            fogEnd = Float.NaN;
            shaderViewScale = Float.NaN;
            Arrays.fill(minimum, Float.POSITIVE_INFINITY);
            Arrays.fill(maximum, Float.NEGATIVE_INFINITY);
            sampling = PACK;
            return;
        }
        if (frames < 3 || ticks < settle + (PACK && index == 0 ? 85 : 3)) return;
        sampling = false;
        verify(c, test);
        capture(c, test.name);
        System.out.println("NO_RENDER PASS " + test.name + " fog=" + fogEnd + " sprites=" + sprites + " stats=" + stats);
        ticks = 0;
        if (++index == tests.size()) openDashboard(c);
    }

    private void checkControls() {
        var rows = DashClientClient.dashboardModules().stream().filter(m -> m.id().equals("No Render")).toList();
        check(rows.size() == 1 && rows.getFirst().category().equals("Render"), "Registration");
        module = rows.getFirst();
        check(DashModuleBindings.bindingFor(module) != null, "No module keybinding");
        var items = DashModuleSettings.controls(module);
        check(items.size() == 7, "Expected seven controls");
        for (var e : Effect.values()) {
            String name = "noRender." + e.name().toLowerCase(Locale.ROOT);
            var item = items.stream().filter(c -> c.id().equals(name)).findFirst().orElseThrow();
            check(item.kind() == DashModuleSettings.Kind.TOGGLE, name);
            controls.put(e, item);
        }
        var subset = EnumSet.of(DARKNESS, MINING_FATIGUE, WITHER);
        select(subset);
        var props = new Properties();
        NoRender.capture(props);
        select(Set.of());
        check(NoRender.apply(props), "Profile reapply");
        NoRender.initialize();
        for (Effect e : Effect.values()) check(controls.get(e).bool() == subset.contains(e), "Profile " + e);
        System.out.println("NO_RENDER PASS registration, seven controls, profile round-trip");
    }

    private void select(Set<Effect> selected) {
        for (Effect e : Effect.values()) {
            var control = controls.get(e);
            boolean target = selected.contains(e);
            if (control.bool() != target) check(control.setValue(target), "Toggle " + e);
            check(control.bool() == target && NoRender.selected(e) == target, "Readback " + e);
        }
    }

    private void enter(Minecraft c, Case test) {
        if (test.inventory != (c.screen instanceof InventoryScreen))
            c.setScreen(test.inventory ? new InventoryScreen(c.player) : null);
        if (module.enabled().getAsBoolean() != test.enabled) module.toggle().run();
        select(test.selected);
        boolean changeSky = index == 0 || tests.get(index - 1).sky != test.sky;
        if (changeSky) Atmosphere.setCommandMode(test.sky);
        boolean fresh = index == 0 || !test.active.equals(tests.get(index - 1).active);
        settle = index == 0 ? 80 : changeSky ? 42 : fresh ? 33 : 8;
        if (!fresh) return;
        active.clear();
        stats = null;
        var local = c.getSingleplayerServer();
        var id = c.player.getUUID();
        boolean setup = index == 0;
        server = local.submit(() -> {
            if (setup) {
                var source = local.createCommandSourceStack().withSuppressedOutput();
                for (String line : List.of("time set 6000", "weather clear 600", "tp @a 0.5 -60 0.5 -90 0",
                        "fill 1 -61 -1 60 -61 1 dirt_path", "fill 8 -60 3 8 -56 3 spruce_log",
                        "fill 16 -60 -5 19 -56 -3 oak_planks", "fill 36 -60 2 40 -52 8 bricks"))
                    local.getCommands().performPrefixedCommand(source, line);
            }
            var player = local.getPlayerList().getPlayer(id);
            check(player != null, "Missing integrated server player");
            player.removeAllEffects();
            player.addEffect(new MobEffectInstance(MobEffects.RESISTANCE, 3600, 4, false, false, true));
            for (var e : test.active)
                player.addEffect(new MobEffectInstance(TYPES.get(e), 3600, 0, false, true, true));
            if (test.name.equals("POISON_CONTROL"))
                player.addEffect(new MobEffectInstance(MobEffects.POISON, 3600, 0, false, true, true));
        });
    }

    private void verify(Minecraft c, Case test) {
        check(ShaderPackDefaults.active() == PACK, test.name + " shader pipeline");
        if (PACK) verifyShader(test);
        check(NoRender.isEnabled() == test.enabled, test.name + " master");
        check(c.player.hasEffect(MobEffects.RESISTANCE) && !NoRender.hides(MobEffects.RESISTANCE)
                && sprites.contains("mob_effect/resistance"), test.name + " unrelated effect " + sprites);
        for (Effect e : Effect.values()) {
            var type = TYPES.get(e);
            check(NoRender.hides(type) == (test.enabled && test.selected.contains(e)), test.name + " policy " + e);
            if (!test.active.contains(e)) continue;
            var instance = c.player.getEffect(type);
            check(instance != null && instance.showIcon() && instance.getAmplifier() == 0 && instance.getDuration() > 0,
                    test.name + " actual effect " + e);
            active.putIfAbsent(e, instance);
            check(instance == active.get(e), test.name + " replaced " + e);
            check(instance.getParticleOptions() instanceof ColorParticleOption particle
                    && NoRender.hidesParticle(particle, c.player.getActiveEffects()) == !test.visible(e),
                    test.name + " particle policy " + e);
            String path = "mob_effect/" + e.name().toLowerCase(Locale.ROOT);
            check(sprites.contains(path) == test.visible(e), test.name + " sprite " + e + " " + sprites);
        }
        var actual = Stats.read(c.player);
        if (stats == null) stats = actual;
        check(stats.equals(actual), test.name + " changed gameplay " + stats + " -> " + actual);
        if (!test.inventory) {
            boolean wither = test.visible(WITHER), poison = test.name.equals("POISON_CONTROL");
            check(sprites.contains("hud/heart/withered_full") == wither
                    && sprites.contains("hud/heart/full") == (!wither && !poison)
                    && sprites.contains("hud/heart/poisoned_full") == poison && sprites.contains("mob_effect/poison") == poison,
                    test.name + " heart style " + sprites);
            if (test.active.contains(NAUSEA))
                check(sprites.contains("nauseaOverlay") == test.visible(NAUSEA)
                        && sprites.contains("distortion") == (!PACK && test.visible(NAUSEA)), test.name + " nausea " + sprites);
            if (test.name.startsWith("MINING_FATIGUE_"))
                check(sprites.contains("guardian") == test.visible(MINING_FATIGUE), test.name + " guardian " + sprites);
            if (test.visible(BLINDNESS)) check(Math.abs(fogEnd - 5) < .2f, test.name + " blindness fog " + fogEnd);
            else if (test.visible(DARKNESS)) check(Math.abs(fogEnd - 15) < .2f, test.name + " darkness fog " + fogEnd);
            else check(fogEnd > 16, test.name + " unexpected fog " + fogEnd);
        }
        check(switch (test.sky) {
            case 4 -> Atmosphere.isModeEnabled(Atmosphere.Mode.SUNRISE);
            case 5 -> Atmosphere.isModeEnabled(Atmosphere.Mode.MIDNIGHT);
            default -> !Atmosphere.isEnabled();
        }, test.name + " sky");
        check(GL11.glGetError() == GL11.GL_NO_ERROR, test.name + " GL error");
    }

    private void capture(Minecraft c, String name) {
        captures.incrementAndGet();
        Screenshot.grab(c.gameDirectory, name + ".png", c.getMainRenderTarget(), 1, message -> captures.decrementAndGet());
    }

    // Access only the dashboard's test selection to capture the actual Render page without hard-coded mouse coordinates.
    private void openDashboard(Minecraft c) {
        var screen = new DashDashboardScreen();
        c.setScreen(screen);
        try {
            var field = DashDashboardScreen.class.getDeclaredField("category");
            field.setAccessible(true);
            for (Object tab : field.getType().getEnumConstants()) if (tab.toString().equals("RENDER")) field.set(screen, tab);
            var filter = DashDashboardScreen.class.getDeclaredMethod("filter");
            filter.setAccessible(true);
            filter.invoke(screen);
            var results = DashDashboardScreen.class.getDeclaredField("results");
            results.setAccessible(true);
            for (Object row : (List<?>) results.get(screen)) {
                var item = row.getClass().getDeclaredField("module");
                item.setAccessible(true);
                if (item.get(row) != module) continue;
                var select = DashDashboardScreen.class.getDeclaredMethod("select", row.getClass());
                select.setAccessible(true);
                select.invoke(screen, row);
                return;
            }
            throw new IllegalStateException("No Render absent from Render page");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not open Render page", e);
        }
    }
}
