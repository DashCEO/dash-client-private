package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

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

    private static final ItemSettings[] SETTINGS = new ItemSettings[ItemKind.values().length];
    private static final Preview[] PREVIEWS = new Preview[SETTINGS.length];
    private static final GizmoStyle[] STYLES = new GizmoStyle[SETTINGS.length];
    private static boolean enabled;
    private static boolean registered;

    static {
        for (int i = 0; i < SEGMENTS; i++) {
            double angle = Math.TAU * i / SEGMENTS;
            UNIT_X[i] = Math.sin(angle);
            UNIT_Z[i] = -Math.cos(angle);
        }
        for (ItemKind kind : ItemKind.values()) setLive(kind, defaultSettings(kind));
    }

    private RadiusVisualizer() {}

    public static ItemSettings defaultSettings(ItemKind kind) {
        return new ItemSettings(true, 1, 34 / 255.0, 3, kind.defaultColor());
    }

    public static ItemSettings settings(ItemKind kind) { return SETTINGS[kind.ordinal()]; }
    public static boolean isEnabled() { return enabled; }

    public static void register() {
        if (registered) return;
        registered = true;
        try {
            Properties stored = InventoryBindSupport.load(config());
            ItemSettings[] next = decode(stored, "", true);
            boolean nextEnabled = bool(stored, "enabled", false);
            for (ItemKind kind : ItemKind.values()) setLive(kind, next[kind.ordinal()]);
            enabled = nextEnabled;
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load Dash Radius Visualizer settings", error);
        }
        WorldRenderEvents.AFTER_ENTITIES.register(context -> render(Minecraft.getInstance()));
    }

    public static void toggle() { setEnabled(!enabled); }

    public static boolean setEnabled(boolean next) {
        if (SaveMode.isPaused() || !save(next, SETTINGS)) return false;
        enabled = next;
        return true;
    }

    public static boolean update(ItemKind kind, ItemSettings next) {
        if (SaveMode.isPaused() || kind == null || next == null) return false;
        ItemSettings[] changed = SETTINGS.clone();
        changed[kind.ordinal()] = next;
        if (!save(enabled, changed)) return false;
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

    /** Same player-relative height as the supplied implementation; never a target-block location. */
    public static Vec3 interpolatedCenter(LocalPlayer player, float partialTick) {
        float partial = Float.isFinite(partialTick) ? Mth.clamp(partialTick, 0, 1) : 1;
        return new Vec3(Mth.lerp(partial, player.xOld, player.getX()),
                Mth.lerp(partial, player.yOld, player.getY()) + player.getBbHeight() - 1.4,
                Mth.lerp(partial, player.zOld, player.getZ()));
    }

    private static void render(Minecraft client) {
        if (!enabled || SaveMode.isPaused() || client.level == null || client.player == null
                || client.options.hideGui || !client.gameRenderer.getMainCamera().isInitialized()) return;
        LocalPlayer player = client.player;
        Preview selected = preview(player.getMainHandItem(), player.getOffhandItem());
        if (selected == null) return;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(
                !client.level.tickRateManager().isEntityFrozen(player));
        Vec3 center = interpolatedCenter(player, partial);
        Vec3[] points = new Vec3[SEGMENTS + 2];
        points[0] = center;
        for (int i = 0; i < SEGMENTS; i++) {
            points[i + 1] = center.add(UNIT_X[i] * selected.radius(), 0, UNIT_Z[i] * selected.radius());
        }
        points[SEGMENTS + 1] = points[1];
        // Minecraft owns camera transforms, depth/blend pipelines, batching and GPU lifetime.
        // No global GL/matrix state is mutated by this module.
        try (var ignored = client.levelRenderer.collectPerFrameGizmos()) {
            Gizmos.addGizmo(new Circle(points, STYLES[selected.kind().ordinal()]));
        }
    }

    private record Circle(Vec3[] points, GizmoStyle style) implements Gizmo {
        @Override public void emit(GizmoPrimitives primitives, float alpha) {
            if (style.hasFill()) primitives.addTriangleFan(points, style.multipliedFill(alpha));
            if (style.hasStroke()) {
                int color = style.multipliedStroke(alpha);
                for (int i = 1; i <= SEGMENTS; i++) {
                    primitives.addLine(points[i], points[i + 1], color, style.strokeWidth());
                }
            }
        }
    }

    private static void setLive(ItemKind kind, ItemSettings next) {
        int index = kind.ordinal();
        SETTINGS[index] = next;
        int fill = ((int) Math.round(next.fillOpacity() * 255) << 24) | (next.color() & 0xFFFFFF);
        PREVIEWS[index] = new Preview(kind, kind.defaultRadius() * next.radiusScale(), next.color(), fill, (float) next.outlineThickness());
        STYLES[index] = GizmoStyle.strokeAndFill(next.color(), (float) next.outlineThickness(), fill);
    }

    static void capture(Properties profile) {
        encode(profile, "radius.", SETTINGS);
    }

    static boolean apply(Properties profile) {
        if (profile.stringPropertyNames().stream().noneMatch(key -> key.startsWith("radius."))) return true;
        if (SaveMode.isPaused()) return false;
        try {
            ItemSettings[] next = decode(profile, "radius.", false);
            if (!save(enabled, next)) return false;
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

    private static boolean save(boolean state, ItemSettings[] next) {
        Properties stored = new Properties();
        stored.setProperty("enabled", Boolean.toString(state));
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
