package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

public final class JumpCircles {
    public enum Mode {
        NORMAL, WAVE;
        public String label() {
            return this == NORMAL ? DashLanguage.text("Звичайний", "Обычный", "Normal")
                    : DashLanguage.text("Хвиля", "Волна", "Wave");
        }
    }

    public record Settings(Mode mode, int durationMs, double radius, double waveStrength, double waveRadius,
                           int waveDurationMs, double distortion, int color) {
        public Settings {
            if (mode == null) mode = Mode.NORMAL;
            durationMs = Math.clamp(durationMs, 200, 3000);
            radius = bound(radius, 0, 5, 1.5);
            waveStrength = bound(waveStrength, 0, 2, .6);
            waveRadius = bound(waveRadius, .5, 10, 3);
            waveDurationMs = Math.clamp(waveDurationMs, 150, 2500);
            distortion = bound(distortion, 0, 3, 1);
            color |= 0xFF000000;
        }
        static Settings defaults() { return new Settings(Mode.NORMAL, 800, 1.5, .6, 3, 600, 1, -8952321); }
        private static double bound(double value, double min, double max, double fallback) {
            return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
        }
    }

    static final List<Instance> ACTIVE = new ArrayList<>();
    private static boolean enabled;
    private static Settings settings = Settings.defaults();

    private JumpCircles() {}

    public static void register() {
        try {
            var p = InventoryBindSupport.load(config());
            enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
            var d = Settings.defaults();
            settings = new Settings(Mode.valueOf(p.getProperty("mode", d.mode().name())),
                    Integer.parseInt(p.getProperty("durationMs", "800")), Double.parseDouble(p.getProperty("radius", "1.5")),
                    Double.parseDouble(p.getProperty("waveStrength", ".6")), Double.parseDouble(p.getProperty("waveRadius", "3")),
                    Integer.parseInt(p.getProperty("waveDurationMs", "600")), Double.parseDouble(p.getProperty("distortion", "1")),
                    Integer.parseInt(p.getProperty("color", Integer.toString(d.color()))));
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load Dash Jump Circles settings", error);
        }
        DashVisualEffects.register();
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
    }

    public static boolean isEnabled() { return enabled; }
    public static Settings settings() { return settings; }

    public static void toggle() {
        if (SaveMode.isPaused()) return;
        if (save(!enabled, settings)) {
            enabled = !enabled;
            reset();
        }
    }

    public static boolean update(Settings next) {
        if (SaveMode.isPaused() || next == null) return false;
        if (!save(enabled, next)) return false;
        settings = next;
        return true;
    }

    private static boolean save(boolean state, Settings next) {
        var p = new Properties();
        p.setProperty("enabled", Boolean.toString(state));
        p.setProperty("mode", next.mode().name());
        p.setProperty("durationMs", Integer.toString(next.durationMs()));
        p.setProperty("radius", Double.toString(next.radius()));
        p.setProperty("waveStrength", Double.toString(next.waveStrength()));
        p.setProperty("waveRadius", Double.toString(next.waveRadius()));
        p.setProperty("waveDurationMs", Integer.toString(next.waveDurationMs()));
        p.setProperty("distortion", Double.toString(next.distortion()));
        p.setProperty("color", Integer.toString(next.color()));
        try {
            InventoryBindSupport.save(config(), p, "Dash Client Jump Circles");
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Dash Jump Circles settings", error);
            return false;
        }
    }

    private static java.nio.file.Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-jump-circles.properties");
    }

    public static void jumped(LivingEntity entity) {
        Minecraft client = Minecraft.getInstance();
        if (!enabled || SaveMode.isPaused() || entity != client.player || client.level == null) return;
        long now = System.nanoTime();
        ACTIVE.removeIf(effect -> effect.expired(now));
        if (ACTIVE.size() >= 128) ACTIVE.removeFirst();
        boolean wave = settings.mode() == Mode.WAVE;
        ACTIVE.add(new Instance(entity.position(), now, wave ? settings.waveDurationMs() : settings.durationMs(),
                wave, (float) settings.waveRadius(), (float) (settings.waveStrength() * settings.distortion())));
    }

    public static void reset() {
        ACTIVE.clear();
        if (!MotionBlur.isEnabled() || SaveMode.isPaused()) DashVisualEffects.releaseResourcesSoon();
    }

    static void capture(Properties profile) {
        Settings value = settings;
        profile.setProperty("jumpCircles.mode", value.mode().name());
        profile.setProperty("jumpCircles.durationMs", Integer.toString(value.durationMs()));
        profile.setProperty("jumpCircles.radius", Double.toString(value.radius()));
        profile.setProperty("jumpCircles.waveStrength", Double.toString(value.waveStrength()));
        profile.setProperty("jumpCircles.waveRadius", Double.toString(value.waveRadius()));
        profile.setProperty("jumpCircles.waveDurationMs", Integer.toString(value.waveDurationMs()));
        profile.setProperty("jumpCircles.distortion", Double.toString(value.distortion()));
        profile.setProperty("jumpCircles.color", Integer.toString(value.color()));
    }

    static boolean apply(Properties profile) {
        if (profile.stringPropertyNames().stream().noneMatch(key -> key.startsWith("jumpCircles."))) return true;
        Settings value = settings;
        try {
            return update(new Settings(Mode.valueOf(profile.getProperty("jumpCircles.mode", value.mode().name())),
                    Integer.parseInt(profile.getProperty("jumpCircles.durationMs", Integer.toString(value.durationMs()))),
                    Double.parseDouble(profile.getProperty("jumpCircles.radius", Double.toString(value.radius()))),
                    Double.parseDouble(profile.getProperty("jumpCircles.waveStrength", Double.toString(value.waveStrength()))),
                    Double.parseDouble(profile.getProperty("jumpCircles.waveRadius", Double.toString(value.waveRadius()))),
                    Integer.parseInt(profile.getProperty("jumpCircles.waveDurationMs", Integer.toString(value.waveDurationMs()))),
                    Double.parseDouble(profile.getProperty("jumpCircles.distortion", Double.toString(value.distortion()))),
                    Integer.parseInt(profile.getProperty("jumpCircles.color", Integer.toString(value.color())))));
        } catch (IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not apply Jump Circles profile settings", error);
            return false;
        }
    }

    static record Instance(Vec3 pos, long createdAt, int lifetimeMs, boolean wave, float maxRadius, float strength) {
        float progress(long now) { return Math.clamp((now - createdAt) / (lifetimeMs * 1_000_000F), 0, 1); }
        boolean expired(long now) { return now - createdAt >= lifetimeMs * 1_000_000L; }
    }

    static float ease(float value) {
        float inverse = 1 - Math.clamp(value, 0, 1);
        return 1 - inverse * inverse * inverse;
    }

    static float waveFade(float progress) {
        return Math.clamp(smooth(progress / .18F) * smooth((1 - progress) / .82F), 0, 1);
    }

    private static float smooth(float value) {
        float bounded = Math.clamp(value, 0, 1);
        return bounded * bounded * (3 - 2 * bounded);
    }
}
