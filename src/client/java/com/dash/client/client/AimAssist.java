package com.dash.client.client;

import com.dash.client.client.core.DashRotationController;
import com.dash.client.client.core.RotationDebug;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

public final class AimAssist {
    static final int PLAYERS_ONLY = 1, INVISIBLE = 2, ARMORED_ONLY = 4, NETHERITE_ONLY = 8, UNARMORED = 16;
    static final int WEAPON_ONLY = 1, SKIP_INVENTORY = 2, SKIP_EATING = 4, CHECK_WALLS = 8,
            HORIZONTAL_ONLY = 16, DISABLE_ON_WORLD_CHANGE = 32;
    static final int SMOOTH_ENTRY = 1, SENSITIVITY = 2, NEAR_SLOWDOWN = 4, AIM_NOISE = 8;

    static final float MIN_SETTING = 0, MIN_RADIUS = 1, MAX_RADIUS = 6, DEFAULT_RADIUS = 4.5F;
    static final int MIN_DURATION_MS = 30, MAX_DURATION_MS = 200, DEFAULT_DURATION_MS = 120;
    static final int MIN_AURA_TURN_SPEED = 60, MAX_AURA_TURN_SPEED = 440, DEFAULT_AURA_TURN_SPEED = 230;
    static final Priority DEFAULT_AURA_PRIORITY = Priority.CROSSHAIR;
    static final boolean DEFAULT_AURA_CRIT_TIMING = true;
    static final int TRACK_PLAYERS = 1, TRACK_MOBS = 2, TRACK_INVISIBLE = 4, TRACK_ARMORED = 8,
            TRACK_UNARMORED = 16, TRACK_NETHERITE = 32, TRACK_TARGET_MASK = 63;
    static final int MIN_TRACK_FOV = 20, MAX_TRACK_FOV = 360, MAX_TRACK_HOLD = 30;
    static final float MIN_CROSSBOW_RANGE = 1, MAX_CROSSBOW_RANGE = 100;
    static final double VANILLA_TURN_SCALE = .15, MIN_MANUAL_STEP = .0075, MAX_MANUAL_STEP = 6;
    static final long SCAN_NANOS = 50_000_000;
    static final TrackingOptions DEFAULT_TRACKING = new TrackingOptions(360, 5, false, true, true,
            TRACK_PLAYERS | TRACK_ARMORED, false, 20);

    private Options options = Options.defaults();
    private final DonorAimController controller = new DonorAimController(() -> options);
    private ResourceKey<Level> dimension;
    private boolean enabled;
    private KeyMapping key;

    void register() {
        key = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.dash-client.aim-assist",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, KeyMapping.Category.MISC));
        DashBindInput.register(key, client -> toggle());
        load();
    }

    void tick(Minecraft client) {
        if (!active(client) || client.isPaused() || !client.isWindowActive() || client.getCameraEntity() != client.player
                || !client.mouseHandler.isMouseGrabbed() || client.getOverlay() != null || client.screen != null
                || DashRotationController.manualOverride()) {
            reset();
            return;
        }
        long start = System.nanoTime();
        try {
            controller.frame();
        } finally {
            RotationDebug.timing(System.nanoTime() - start);
        }
    }

    private boolean active(Minecraft client) {
        return enabled && !SaveMode.isPaused() && client.player != null && client.level != null
                && client.player.isAlive() && !client.player.isSpectator() && !client.player.isSleeping();
    }

    void recordAttack(Minecraft client, LivingEntity target) {
        if (active(client)) controller.recordAttack(target);
    }

    void reset() {
        controller.reset();
        DashRotationController.reset(Minecraft.getInstance(), DashRotationController.Owner.AIM_ASSIST);
    }

    boolean isEnabled() { return enabled; }
    KeyMapping key() { return key; }
    Options options() { return options; }
    LivingEntity currentTarget() { return controller.target(); }

    boolean toggle() {
        if (SaveMode.isPaused() || !save(!enabled, options)) return false;
        enabled = !enabled;
        reset();
        return true;
    }

    boolean updateOptions(Options next) {
        if (SaveMode.isPaused() || !save(enabled, next)) return false;
        options = next;
        reset();
        return true;
    }

    // Keep the last dimension independent of transient mouse/owner resets.
    void observeWorld(Minecraft client) {
        if (client.level == null) return;
        ResourceKey<Level> next = client.level.dimension();
        boolean changed = dimension != null && !dimension.equals(next);
        dimension = next;
        if (!changed || !enabled) return;
        reset();
        if (options.condition(DISABLE_ON_WORLD_CHANGE)) {
            enabled = false;
            save(false, options);
        }
    }

    void disconnect() {
        dimension = null;
        reset();
    }

    void capture(Properties values) { options.write(values, "aim.donor."); }

    boolean apply(Properties values) {
        return !values.containsKey("aim.donor.rotation")
                || updateOptions(Options.read(values, "aim.donor.", options));
    }

    private void load() {
        try {
            var values = InventoryBindSupport.load(file());
            enabled = Boolean.parseBoolean(values.getProperty("enabled", "false"));
            options = Options.read(values, "", Options.defaults());
            if (!values.containsKey("rotation") && values.containsKey("radius")) {
                var legacy = new Settings(number(values, "strength", .5F), number(values, "smoothness", .5F),
                        number(values, "radius", DEFAULT_RADIUS), DEFAULT_DURATION_MS, Mode.TRACK,
                        DEFAULT_AURA_TURN_SPEED, DEFAULT_AURA_PRIORITY, DEFAULT_AURA_CRIT_TIMING);
                options = legacyOptions(legacy, legacyTracking(values));
            }
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load Aim Assist settings", error);
        }
    }

    private static TrackingOptions legacyTracking(Properties values) {
        return new TrackingOptions(integer(values, "trackingFov", 360), integer(values, "trackingHoldSeconds", 5),
                flag(values, "trackingOnlyLastHit", false), flag(values, "trackingWeaponOnly", true),
                flag(values, "trackingHorizontalOnly", true), integer(values, "trackingTargets",
                TRACK_PLAYERS | TRACK_ARMORED), flag(values, "trackingCrossbowAim", false),
                (float) decimal(values, "trackingCrossbowRange", 20));
    }

    private static boolean save(boolean enabled, Options options) {
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(enabled));
        options.write(values, "");
        try {
            InventoryBindSupport.save(file(), values, "Dash Aim Assist");
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Aim Assist settings", error);
            return false;
        }
    }

    private static Path file() { return InventoryBindSupport.configFile("dash-aim-assist.properties"); }

    // Legacy profiles and input hooks remain readable while donor Options own runtime behavior.
    Settings settings() {
        return new Settings((float) options.free.correction, (float) ((options.legit.smoothing - .2) / 2.8),
                (float) options.range, DEFAULT_DURATION_MS, Mode.TRACK, DEFAULT_AURA_TURN_SPEED,
                options.priority, DEFAULT_AURA_CRIT_TIMING);
    }

    TrackingOptions trackingOptions() {
        int targets = options.target(PLAYERS_ONLY) ? TRACK_PLAYERS : TRACK_PLAYERS | TRACK_MOBS;
        if (options.target(INVISIBLE)) targets |= TRACK_INVISIBLE;
        if (options.target(UNARMORED)) targets |= TRACK_UNARMORED;
        targets |= TRACK_ARMORED;
        if (options.target(NETHERITE_ONLY)) targets |= TRACK_NETHERITE;
        return new TrackingOptions((int) options.fov, options.holdSeconds, options.onlyLastHit,
                options.condition(WEAPON_ONLY), options.condition(HORIZONTAL_ONLY), targets,
                options.crossbowAim, (float) options.crossbowRange);
    }

    boolean update(Settings next) { return update(next, trackingOptions()); }
    boolean updateTracking(TrackingOptions next) { return update(settings(), next); }
    boolean update(Settings settings, TrackingOptions tracking) { return updateOptions(legacyOptions(settings, tracking)); }

    private Options legacyOptions(Settings settings, TrackingOptions tracking) {
        int targets = tracking.targets(TRACK_MOBS) ? 0 : PLAYERS_ONLY;
        if (tracking.targets(TRACK_INVISIBLE)) targets |= INVISIBLE;
        if (tracking.targets(TRACK_UNARMORED)) targets |= UNARMORED;
        if (tracking.targets(TRACK_NETHERITE)) targets |= NETHERITE_ONLY;
        int conditions = options.conditions & ~(WEAPON_ONLY | HORIZONTAL_ONLY);
        if (tracking.weaponOnly) conditions |= WEAPON_ONLY;
        if (tracking.horizontalOnly) conditions |= HORIZONTAL_ONLY;
        return new Options(options.rotation, settings.auraPriority, settings.radius, tracking.fovDegrees,
                tracking.holdSeconds, tracking.onlyLastHit, tracking.crossbowAim, tracking.crossbowRange,
                targets, conditions,
                new FreeOptions(options.free.speed, settings.strength, options.free.lowerFreedom,
                        options.free.behaviors, options.free.slowdownAngle),
                new LegitOptions(options.legit.speed, .2 + settings.smoothness * 2.8,
                        options.legit.maxLerp, options.legit.minLerp, options.legit.randomize));
    }

    // The supplied Aim Assist steers the view and never queues or dispatches attacks.
    Input correct(Minecraft client, LocalPlayer player, double yaw, double pitch, boolean physicalMovement) { return null; }
    boolean queueSmartAttack(Minecraft client) { return false; }
    boolean blocksOtherAttacks(Minecraft client) { return false; }
    void attackWhenReady(Minecraft client, BooleanSupplier vanillaAttack) {}
    AuraStatus auraStatus(Minecraft client) { return null; }

    static boolean scheduled(long now, long until) { return until != 0 && now < until; }
    static Vec3 aimPoint(AABB box) { return new Vec3((box.minX + box.maxX) * .5, box.minY + box.getYsize() * .78, (box.minZ + box.maxZ) * .5); }
    static boolean hits(AABB box, Vec3 eye, Vec3 look, double distance) { return box.clip(eye, eye.add(look.scale(distance))).isPresent(); }
    static double alignment(Vec3 eye, Vec3 point, Vec3 look) {
        Vec3 delta = point.subtract(eye);
        return delta.lengthSqr() < 1.0E-6 ? 1 : look.dot(delta.normalize());
    }
    static boolean isVisible(LocalPlayer player, Vec3 eye, Vec3 point) {
        return player.level().clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player)).getType() == HitResult.Type.MISS;
    }

    enum Rotation { FREE, LEGIT }
    enum Mode { SMART, AURA, TRACK }
    enum Priority { NEAREST, CROSSHAIR, LOWEST_HEALTH }
    enum AuraState { LOCAL_ONLY, SEARCHING, SWEEPING, TURNING, RECHARGING, WAITING_FOR_CRIT, READY, DISPATCHED, UNAVAILABLE }
    record AuraStatus(String targetName, int targetCount, AuraState state) {}

    record Options(Rotation rotation, Priority priority, double range, double fov, int holdSeconds,
                   boolean onlyLastHit, boolean crossbowAim, double crossbowRange,
                   int targets, int conditions, FreeOptions free, LegitOptions legit) {
        Options {
            if (rotation == null || priority == null || free == null || legit == null)
                throw new IllegalArgumentException("Aim Assist mode and options are required");
            range = bounded(range, 1, 6, 4.5);
            fov = bounded(fov, 20, 360, 360);
            holdSeconds = Mth.clamp(holdSeconds, 0, 30);
            crossbowRange = bounded(crossbowRange, 1, 100, 20);
            targets &= 31;
            conditions &= 63;
        }

        static Options defaults() {
            return new Options(Rotation.FREE, Priority.CROSSHAIR, 4.5, 360, 5, false, false, 20,
                    PLAYERS_ONLY, WEAPON_ONLY | SKIP_INVENTORY | SKIP_EATING | CHECK_WALLS | HORIZONTAL_ONLY,
                    new FreeOptions(15, .5, 0, 15, 6), new LegitOptions(1, 1, 1.5, .05, true));
        }
        boolean target(int flag) { return (targets & flag) != 0; }
        boolean condition(int flag) { return (conditions & flag) != 0; }

        void write(Properties p, String prefix) {
            p.setProperty(prefix + "rotation", rotation.name());
            p.setProperty(prefix + "priority", priority.name());
            p.setProperty(prefix + "range", Double.toString(range));
            p.setProperty(prefix + "fov", Double.toString(fov));
            p.setProperty(prefix + "holdSeconds", Integer.toString(holdSeconds));
            p.setProperty(prefix + "onlyLastHit", Boolean.toString(onlyLastHit));
            p.setProperty(prefix + "crossbowAim", Boolean.toString(crossbowAim));
            p.setProperty(prefix + "crossbowRange", Double.toString(crossbowRange));
            p.setProperty(prefix + "targets", Integer.toString(targets));
            p.setProperty(prefix + "conditions", Integer.toString(conditions));
            p.setProperty(prefix + "free.speed", Double.toString(free.speed));
            p.setProperty(prefix + "free.correction", Double.toString(free.correction));
            p.setProperty(prefix + "free.lowerFreedom", Double.toString(free.lowerFreedom));
            p.setProperty(prefix + "free.behaviors", Integer.toString(free.behaviors));
            p.setProperty(prefix + "free.slowdownAngle", Double.toString(free.slowdownAngle));
            p.setProperty(prefix + "legit.speed", Double.toString(legit.speed));
            p.setProperty(prefix + "legit.smoothing", Double.toString(legit.smoothing));
            p.setProperty(prefix + "legit.maxLerp", Double.toString(legit.maxLerp));
            p.setProperty(prefix + "legit.minLerp", Double.toString(legit.minLerp));
            p.setProperty(prefix + "legit.randomize", Boolean.toString(legit.randomize));
        }

        static Options read(Properties p, String prefix, Options d) {
            return new Options(enumeration(p, prefix + "rotation", d.rotation),
                    enumeration(p, prefix + "priority", d.priority),
                    decimal(p, prefix + "range", d.range), decimal(p, prefix + "fov", d.fov),
                    integer(p, prefix + "holdSeconds", d.holdSeconds),
                    flag(p, prefix + "onlyLastHit", d.onlyLastHit), flag(p, prefix + "crossbowAim", d.crossbowAim),
                    decimal(p, prefix + "crossbowRange", d.crossbowRange), integer(p, prefix + "targets", d.targets),
                    integer(p, prefix + "conditions", d.conditions),
                    new FreeOptions(decimal(p, prefix + "free.speed", d.free.speed),
                            decimal(p, prefix + "free.correction", d.free.correction),
                            decimal(p, prefix + "free.lowerFreedom", d.free.lowerFreedom),
                            integer(p, prefix + "free.behaviors", d.free.behaviors),
                            decimal(p, prefix + "free.slowdownAngle", d.free.slowdownAngle)),
                    new LegitOptions(decimal(p, prefix + "legit.speed", d.legit.speed),
                            decimal(p, prefix + "legit.smoothing", d.legit.smoothing),
                            decimal(p, prefix + "legit.maxLerp", d.legit.maxLerp),
                            decimal(p, prefix + "legit.minLerp", d.legit.minLerp),
                            flag(p, prefix + "legit.randomize", d.legit.randomize)));
        }
    }

    record FreeOptions(double speed, double correction, double lowerFreedom, int behaviors, double slowdownAngle) {
        FreeOptions {
            speed = bounded(speed, 5, 20, 15);
            correction = bounded(correction, .1, 1, .5);
            lowerFreedom = bounded(lowerFreedom, -1, 1, 0);
            behaviors &= 15;
            slowdownAngle = bounded(slowdownAngle, 1, 20, 6);
        }
    }

    record LegitOptions(double speed, double smoothing, double maxLerp, double minLerp, boolean randomize) {
        LegitOptions {
            speed = bounded(speed, .1, 3, 1);
            smoothing = bounded(smoothing, .2, 3, 1);
            maxLerp = bounded(maxLerp, .2, 2.5, 1.5);
            minLerp = bounded(minLerp, .01, .5, .05);
        }
    }

    record Settings(float strength, float smoothness, float radius, int durationMs, Mode mode,
                    int auraTurnSpeed, Priority auraPriority, boolean auraCritTiming) {
        Settings {
            strength = (float) bounded(strength, 0, 1, .5);
            smoothness = (float) bounded(smoothness, 0, 1, .5);
            radius = (float) bounded(radius, 1, 6, 4.5);
            durationMs = Mth.clamp(durationMs, MIN_DURATION_MS, MAX_DURATION_MS);
            auraTurnSpeed = Mth.clamp(auraTurnSpeed, MIN_AURA_TURN_SPEED, MAX_AURA_TURN_SPEED);
            if (mode == null) mode = Mode.TRACK;
            if (auraPriority == null) auraPriority = Priority.CROSSHAIR;
        }
    }

    record TrackingOptions(int fovDegrees, int holdSeconds, boolean onlyLastHit, boolean weaponOnly,
                           boolean horizontalOnly, int targetsMask, boolean crossbowAim, float crossbowRange) {
        TrackingOptions {
            fovDegrees = Mth.clamp(fovDegrees, MIN_TRACK_FOV, MAX_TRACK_FOV);
            holdSeconds = Mth.clamp(holdSeconds, 0, MAX_TRACK_HOLD);
            targetsMask &= TRACK_TARGET_MASK;
            crossbowRange = (float) bounded(crossbowRange, 1, 100, 20);
        }
        boolean targets(int flag) { return (targetsMask & flag) != 0; }
    }

    public record Input(double yaw, double pitch) {}

    private static double bounded(double value, double min, double max, double fallback) {
        return Double.isFinite(value) ? Mth.clamp(value, min, max) : fallback;
    }
    private static double decimal(Properties p, String key, double fallback) {
        try { return Double.parseDouble(p.getProperty(key, Double.toString(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }
    private static float number(Properties p, String key, float fallback) { return (float) decimal(p, key, fallback); }
    private static int integer(Properties p, String key, int fallback) {
        try { return Integer.parseInt(p.getProperty(key, Integer.toString(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }
    private static boolean flag(Properties p, String key, boolean fallback) {
        String value = p.getProperty(key);
        return value == null ? fallback : Boolean.parseBoolean(value);
    }
    private static <T extends Enum<T>> T enumeration(Properties p, String key, T fallback) {
        try { return Enum.valueOf(fallback.getDeclaringClass(), p.getProperty(key, fallback.name())); }
        catch (IllegalArgumentException ignored) { return fallback; }
    }
}
