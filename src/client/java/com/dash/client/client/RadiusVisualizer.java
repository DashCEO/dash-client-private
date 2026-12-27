package com.dash.client.client;

import com.dash.client.client.render.PackWorldOverlays;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Player-relative display port of Item_radius.java. Its supplied radii are local
 * display presets, not measured server ranges, placement predictions or activation confirmation.
 */
public final class RadiusVisualizer {
    // Keep the supplied 360-segment fan/outline, but compute trigonometry once.
    private static final int SEGMENTS = 360;
    private static final double[] UNIT_X = new double[SEGMENTS];
    private static final double[] UNIT_Z = new double[SEGMENTS];

    /** Declaration order retains the original precedence across both hands. */
    public enum ItemKind {
        ENDER_EYE("ender_eye", 10, 0x8800FFFF),
        SUGAR("sugar", 10, 0x88FFFFFF),
        FIRE_CHARGE("fire_charge", 10, 0x88FF7F00),
        PHANTOM_MEMBRANE("phantom_membrane", 2, 0x880000FF);

        private final String id;
        private final double defaultRadius;
        private final int defaultColor;

        ItemKind(String id, double defaultRadius, int defaultColor) {
            this.id = id;
            this.defaultRadius = defaultRadius;
            this.defaultColor = defaultColor;
        }

        public String id() { return id; }
        public double defaultRadius() { return defaultRadius; }
        public boolean fixedRadius() { return this == ENDER_EYE || this == SUGAR; }
        public int defaultColor() { return defaultColor; }
        public String label() {
            return switch (this) {
                case ENDER_EYE -> DashLanguage.text("Око Ендера", "Око Эндера", "Ender Eye");
                case SUGAR -> DashLanguage.text("Цукор", "Сахар", "Sugar");
                case FIRE_CHARGE -> DashLanguage.text("Вогняний заряд", "Огненный заряд", "Fire Charge");
                case PHANTOM_MEMBRANE -> DashLanguage.text("Мембрана фантома", "Мембрана фантома", "Phantom Membrane");
            };
        }

        private boolean matches(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return false;
            return stack.is(switch (this) {
                case ENDER_EYE -> Items.ENDER_EYE;
                case SUGAR -> Items.SUGAR;
                case FIRE_CHARGE -> Items.FIRE_CHARGE;
                case PHANTOM_MEMBRANE -> Items.PHANTOM_MEMBRANE;
            });
        }
    }

    public record ItemSettings(boolean show, double radiusScale, double fillOpacity,
                               double outlineThickness, int color) {
        public ItemSettings {
            radiusScale = bounded(radiusScale, .1, 3, 1);
            fillOpacity = bounded(fillOpacity, 0, 1, 34 / 255.0);
            outlineThickness = bounded(outlineThickness, .5, 6, 3);
            // The source uses 0x88 outline alpha. Fill alpha has its own setting.
            color = 0x88000000 | (color & 0xFFFFFF);
        }
    }

    /** Actual display parameters selected by the same path used during rendering. */
    public record Preview(ItemKind kind, double radius, int color, int fillColor, float thickness) {}

    /** Measurements of the actual world-space fan passed to Minecraft, before camera projection. */
    record Measurement(ItemKind kind, Vec3 center, int vertices, double minimum, double maximum, double verticalError,
                       Vec3 south, Vec3 west, Vec3 north, Vec3 east) {}
    private static final double SURFACE_OFFSET = .001;
    private static final GroundSamples GROUND = new GroundSamples();
    private static final int MARKER = 0xFFFFDF57;
    private static final TextGizmo.Style DISTANCE_STYLE = TextGizmo.Style.forColorAndCentered(MARKER).withScale(.48f);
    private static Measurement measurement;
    private static boolean measuring;
    private static final ItemSettings[] SETTINGS = new ItemSettings[ItemKind.values().length];
    private static final Preview[] PREVIEWS = new Preview[SETTINGS.length];
    private static final GizmoStyle[] STYLES = new GizmoStyle[SETTINGS.length];
    private static boolean enabled;
    private static boolean registered;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            // Clockwise ordering retains the upward-facing fan winding.
            double angle = -Math.TAU * i / SEGMENTS;
            UNIT_X[i] = Math.sin(angle);
            UNIT_Z[i] = Math.cos(angle);
        }
        for (ItemKind kind : ItemKind.values()) setLive(kind, defaultSettings(kind));
    }

    private RadiusVisualizer() {}

    public static ItemSettings defaultSettings(ItemKind kind) {
        return new ItemSettings(true, 1, 34 / 255.0, 3, kind.defaultColor());
    }

    public static ItemSettings settings(ItemKind kind) { return SETTINGS[kind.ordinal()]; }
    public static boolean isEnabled() { return enabled; }
    public static boolean isMeasuring() { return measuring; }
    static Measurement measurement() { return !enabled || SaveMode.isPaused() || !measuring ? null : measurement; }

    public static void register() {
        if (registered) return;
        registered = true;
        try {
            Properties stored = InventoryBindSupport.load(config());
            ItemSettings[] next = decode(stored, "", true);
            boolean nextEnabled = bool(stored, "enabled", false);
            measuring = bool(stored, "measure", false);
            for (ItemKind kind : ItemKind.values()) setLive(kind, next[kind.ordinal()]);
            enabled = nextEnabled;
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load Dash Radius Visualizer settings", error);
        }
        WorldRenderEvents.AFTER_ENTITIES.register(context -> render(Minecraft.getInstance()));
    }

    public static void toggle() { setEnabled(!enabled); }

    public static boolean setEnabled(boolean next) {
        if (SaveMode.isPaused() || !save(next, measuring, SETTINGS)) return false;
        enabled = next;
        measurement = null;
        return true;
    }

    public static boolean setMeasuring(boolean next) {
        if (SaveMode.isPaused() || !save(enabled, next, SETTINGS)) return false;
        measuring = next;
        measurement = null;
        return true;
    }

    public static boolean update(ItemKind kind, ItemSettings next) {
        if (SaveMode.isPaused() || kind == null || next == null) return false;
        ItemSettings[] changed = SETTINGS.clone();
        changed[kind.ordinal()] = next;
        if (!save(enabled, measuring, changed)) return false;
        setLive(kind, next);
        return true;
    }

    /** One ring, matching source precedence; a disabled item does not mask the other hand. */
    public static Preview preview(ItemStack main, ItemStack off) {
        if (!enabled || SaveMode.isPaused()) return null;
        for (ItemKind kind : ItemKind.values()) {
            if (settings(kind).show() && (kind.matches(main) || kind.matches(off))) return PREVIEWS[kind.ordinal()];
        }
        return null;
    }

    /** Match Camera.setup's interpolation for the player's feet, independent of view direction. */
    public static Vec3 interpolatedCenter(LocalPlayer player, float partialTick) {
        float partial = Float.isFinite(partialTick) ? Mth.clamp(partialTick, 0, 1) : 1;
        return new Vec3(Mth.lerp(partial, player.xo, player.getX()),
                Mth.lerp(partial, player.yo, player.getY()),
                Mth.lerp(partial, player.zo, player.getZ()));
    }

    private static Vec3 legacyCenter(LocalPlayer player, float partial) {
        partial = Float.isFinite(partial) ? Mth.clamp(partial, 0, 1) : 1;
        return new Vec3(Mth.lerp(partial, player.xOld, player.getX()),
                Mth.lerp(partial, player.yOld, player.getY()) + player.getBbHeight() - 1.4,
                Mth.lerp(partial, player.zOld, player.getZ()));
    }

    // A ring 0.4 above a flat floor projects onto the ground at ~13.28 blocks
    // from a standing first-person camera. Sample support, including during
    // jumps. Only Y follows terrain. Never snap X/Z to block centers.
    private static final class GroundSamples {
        private static final int SIDE = 23, DEPTH = 6;
        private final VoxelShape[] shapes = new VoxelShape[SIDE * SIDE * DEPTH];
        private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
        private int x0, top, z0, tick = Integer.MIN_VALUE, playerId;

        void begin(Vec3 feet, LocalPlayer player) {
            int x = Mth.floor(feet.x) - SIDE / 2, y = Mth.floor(feet.y + .00001), z = Mth.floor(feet.z) - SIDE / 2;
            if (tick == player.tickCount && playerId == player.getId() && x0 == x && top == y && z0 == z) return;
            tick = player.tickCount;
            playerId = player.getId();
            x0 = x;
            top = y;
            z0 = z;
            Arrays.fill(shapes, null);
        }

        double height(ClientLevel level, double x, double z, double ceiling, double fallback) {
            int bx = Mth.floor(x), bz = Mth.floor(z);
            int base = ((bx - x0) * SIDE + bz - z0) * DEPTH;
            for (int i = 0; i < DEPTH; i++) {
                int y = top - i;
                if (y >= ceiling) continue;
                VoxelShape shape = shapes[base + i];
                if (shape == null) {
                    if (level.getChunkSource().getChunkNow(bx >> 4, bz >> 4) == null) return fallback;
                    block.set(bx, y, bz);
                    shapes[base + i] = shape = level.getBlockState(block).getCollisionShape(level, block);
                }
                if (shape.isEmpty()) continue;
                // For a vertical ray, VoxelShape.max expects the next axes Z, X.
                double surface = y + shape.max(Direction.Axis.Y, z - bz, x - bx);
                if (Double.isFinite(surface) && surface <= ceiling) return surface;
            }
            return fallback;
        }
    }

    static Vec3[] ring(ClientLevel level, LocalPlayer player, float partial, Preview selected) {
        boolean grounded = selected.kind().fixedRadius();
        Vec3 center = grounded ? interpolatedCenter(player, partial) : legacyCenter(player, partial);
        double floor = center.y;
        if (grounded) {
            GROUND.begin(center, player);
            floor = GROUND.height(level, center.x, center.z, center.y + .00001, center.y);
            center = new Vec3(center.x, floor + SURFACE_OFFSET, center.z);
        }
        Vec3[] points = new Vec3[SEGMENTS + 2];
        points[0] = center;
        for (int i = 0; i < SEGMENTS; i++) {
            double x = center.x + UNIT_X[i] * selected.radius();
            double z = center.z + UNIT_Z[i] * selected.radius();
            double y = grounded ? GROUND.height(level, x, z, floor + 1.00001, floor) + SURFACE_OFFSET : center.y;
            points[i + 1] = new Vec3(x, y, z);
        }
        points[SEGMENTS + 1] = points[1];
        return points;
    }

    private static void render(Minecraft client) {
        measurement = null;
        if (!enabled || SaveMode.isPaused() || client.level == null || client.player == null
                || client.options.hideGui || !client.gameRenderer.getMainCamera().isInitialized()) return;
        LocalPlayer player = client.player;
        Preview selected = preview(player.getMainHandItem(), player.getOffhandItem());
        if (selected == null) return;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(
                !client.level.tickRateManager().isEntityFrozen(player));
        Vec3[] points = ring(client.level, player, partial, selected);
        // Minecraft owns camera transforms, depth/blend pipelines, batching and GPU lifetime.
        // No global GL/matrix state is mutated by this module.
        try (var ignored = PackWorldOverlays.collect(client)) {
            Gizmos.addGizmo(new Circle(points, STYLES[selected.kind().ordinal()], selected.kind()));
        }
    }

    private record Circle(Vec3[] points, GizmoStyle style, ItemKind kind) implements Gizmo {
        @Override public void emit(GizmoPrimitives primitives, float alpha) {
            if (!enabled || SaveMode.isPaused()) return;
            if (style.hasFill()) primitives.addTriangleFan(points, style.multipliedFill(alpha));
            if (style.hasStroke()) {
                int color = style.multipliedStroke(alpha);
                for (int i = 1; i <= SEGMENTS; i++) {
                    primitives.addLine(points[i], points[i + 1], color, style.strokeWidth());
                }
            }
            if (measuring) measure(primitives);
        }

        private void measure(GizmoPrimitives primitives) {
            Vec3 center = points[0];
            double min = Double.POSITIVE_INFINITY, max = 0, heightError = 0;
            // Skip the duplicated closing vertex. Do not use the requested radius as evidence.
            int count = points.length - 2;
            for (int i = 1; i <= count; i++) {
                Vec3 vertex = points[i];
                double distance = Math.hypot(vertex.x - center.x, vertex.z - center.z);
                min = Math.min(min, distance);
                max = Math.max(max, distance);
                heightError = Math.max(heightError, Math.abs(vertex.y - center.y));
            }
            measurement = new Measurement(kind, center, count, min, max, heightError,
                    points[1], points[1 + count / 4], points[1 + count / 2], points[1 + 3 * count / 4]);
            primitives.addPoint(center, MARKER, 7);
            String label = Math.abs(max - min) < 1e-7
                    ? String.format(Locale.ROOT, "R %.3f", min)
                    : String.format(Locale.ROOT, "R %.3f – %.3f", min, max);
            for (int i = 1; i <= count; i += SEGMENTS / 4) {
                Vec3 edge = points[i];
                primitives.addLine(center, edge, MARKER, 1.5f);
                primitives.addPoint(edge, MARKER, 5);
                // Keep the readout clear of each spoke, even on diagonal camera views.
                if (min >= 3) {
                    Vec3 marker = center.lerp(points[i + SEGMENTS / 24], .43);
                    primitives.addText(marker.add(0, .25, 0), label, DISTANCE_STYLE);
                }
            }
            if (min < 3) primitives.addText(center.add(0, 1.75, 0), label, DISTANCE_STYLE);
        }
    }

    private static void setLive(ItemKind kind, ItemSettings next) {
        int index = kind.ordinal();
        SETTINGS[index] = next;
        int fill = ((int) Math.round(next.fillOpacity() * 255) << 24) | (next.color() & 0xFFFFFF);
        // Retain old profile scale values for round-trips without scaling the two fixed rings.
        double radius = kind.fixedRadius() ? kind.defaultRadius() : kind.defaultRadius() * next.radiusScale();
        PREVIEWS[index] = new Preview(kind, radius, next.color(), fill, (float) next.outlineThickness());
        STYLES[index] = GizmoStyle.strokeAndFill(next.color(), (float) next.outlineThickness(), fill);
    }

    static void capture(Properties profile) {
        encode(profile, "radius.", SETTINGS);
        profile.setProperty("radius.measure", Boolean.toString(measuring));
    }

    static boolean apply(Properties profile) {
        if (profile.stringPropertyNames().stream().noneMatch(key -> key.startsWith("radius."))) return true;
        if (SaveMode.isPaused()) return false;
        try {
            ItemSettings[] next = decode(profile, "radius.", false);
            boolean nextMeasuring = bool(profile, "radius.measure", measuring);
            if (!save(enabled, nextMeasuring, next)) return false;
            measuring = nextMeasuring;
            measurement = null;
            for (ItemKind kind : ItemKind.values()) setLive(kind, next[kind.ordinal()]);
            return true;
        } catch (IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not apply Radius Visualizer profile settings", error);
            return false;
        }
    }

    private static ItemSettings[] decode(Properties stored, String prefix, boolean defaults) {
        ItemSettings[] next = new ItemSettings[SETTINGS.length];
        for (ItemKind kind : ItemKind.values()) {
            ItemSettings fallback = defaults ? defaultSettings(kind) : settings(kind);
            String key = prefix + kind.id() + ".";
            next[kind.ordinal()] = new ItemSettings(bool(stored, key + "show", fallback.show()),
                    number(stored, key + "scale", fallback.radiusScale()),
                    number(stored, key + "opacity", fallback.fillOpacity()),
                    number(stored, key + "thickness", fallback.outlineThickness()),
                    Integer.parseInt(stored.getProperty(key + "color", Integer.toString(fallback.color()))));
        }
        return next;
    }

    private static void encode(Properties stored, String prefix, ItemSettings[] settings) {
        for (ItemKind kind : ItemKind.values()) {
            ItemSettings value = settings[kind.ordinal()];
            String key = prefix + kind.id() + ".";
            stored.setProperty(key + "show", Boolean.toString(value.show()));
            stored.setProperty(key + "scale", Double.toString(value.radiusScale()));
            stored.setProperty(key + "opacity", Double.toString(value.fillOpacity()));
            stored.setProperty(key + "thickness", Double.toString(value.outlineThickness()));
            stored.setProperty(key + "color", Integer.toString(value.color()));
        }
    }

    private static boolean save(boolean state, boolean measure, ItemSettings[] next) {
        Properties stored = new Properties();
        stored.setProperty("enabled", Boolean.toString(state));
        stored.setProperty("measure", Boolean.toString(measure));
        encode(stored, "", next);
        try {
            InventoryBindSupport.save(config(), stored, "Dash Client player-relative Radius Visualizer display presets");
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Dash Radius Visualizer settings", error);
            return false;
        }
    }

    private static Path config() { return FabricLoader.getInstance().getConfigDir().resolve("dash-radius-visualizer.properties"); }

    private static double number(Properties values, String key, double fallback) {
        return Double.parseDouble(values.getProperty(key, Double.toString(fallback)));
    }

    private static boolean bool(Properties values, String key, boolean fallback) {
        String value = values.getProperty(key, Boolean.toString(fallback));
        if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException("Invalid radius boolean: " + key);
        return Boolean.parseBoolean(value);
    }

    private static double bounded(double value, double min, double max, double fallback) {
        return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
    }
}
