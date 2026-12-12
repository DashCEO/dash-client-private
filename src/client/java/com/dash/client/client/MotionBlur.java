package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.Properties;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

public final class MotionBlur {
    public record Settings(double strength, int samples, boolean depth, boolean centered,
                           boolean thirdPerson, boolean refreshCompensation) {
        public Settings {
            strength = Double.isFinite(strength) ? Math.clamp(strength, 0, 3) : 1;
            samples = Math.clamp(samples, 4, 128);
        }
        static Settings defaults() { return new Settings(1, 32, true, false, false, true); }
    }

    private static boolean enabled;
    private static Settings settings = Settings.defaults();

    private MotionBlur() {}

    public static void register() {
        try {
            var p = InventoryBindSupport.load(config());
            enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
            settings = new Settings(Double.parseDouble(p.getProperty("strength", "1")),
                    Integer.parseInt(p.getProperty("samples", "32")), Boolean.parseBoolean(p.getProperty("depth", "true")),
                    Boolean.parseBoolean(p.getProperty("centered", "false")), Boolean.parseBoolean(p.getProperty("thirdPerson", "false")),
                    Boolean.parseBoolean(p.getProperty("refreshCompensation", "true")));
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not load Dash Motion Blur settings", error);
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
        if (next == null || SaveMode.isPaused()) return false;
        if (!save(enabled, next)) return false;
        settings = next;
        reset();
        return true;
    }

    private static boolean save(boolean state, Settings next) {
        var p = new Properties();
        p.setProperty("enabled", Boolean.toString(state));
        p.setProperty("strength", Double.toString(next.strength()));
        p.setProperty("samples", Integer.toString(next.samples()));
        p.setProperty("depth", Boolean.toString(next.depth()));
        p.setProperty("centered", Boolean.toString(next.centered()));
        p.setProperty("thirdPerson", Boolean.toString(next.thirdPerson()));
        p.setProperty("refreshCompensation", Boolean.toString(next.refreshCompensation()));
        try {
            InventoryBindSupport.save(config(), p, "Dash Client Motion Blur");
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Dash Motion Blur settings", error);
            return false;
        }
    }

    private static java.nio.file.Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-motion-blur.properties");
    }

    static boolean requested() {
        Minecraft client = Minecraft.getInstance();
        return enabled && !SaveMode.isPaused() && settings.strength() > 0 && client.level != null
                && !client.gameRenderer.isPanoramicMode() && (settings.thirdPerson() || client.options.getCameraType().isFirstPerson());
    }

    public static void reset() {
        DashVisualEffects.resetHistory();
        if (!enabled || SaveMode.isPaused()) DashVisualEffects.releaseResourcesSoon();
    }

    static void capture(Properties profile) {
        Settings value = settings;
        profile.setProperty("motionBlur.strength", Double.toString(value.strength()));
        profile.setProperty("motionBlur.samples", Integer.toString(value.samples()));
        profile.setProperty("motionBlur.depth", Boolean.toString(value.depth()));
        profile.setProperty("motionBlur.centered", Boolean.toString(value.centered()));
        profile.setProperty("motionBlur.thirdPerson", Boolean.toString(value.thirdPerson()));
        profile.setProperty("motionBlur.refreshCompensation", Boolean.toString(value.refreshCompensation()));
    }

    static boolean apply(Properties profile) {
        if (profile.stringPropertyNames().stream().noneMatch(key -> key.startsWith("motionBlur."))) return true;
        Settings value = settings;
        try {
            return update(new Settings(Double.parseDouble(profile.getProperty("motionBlur.strength", Double.toString(value.strength()))),
                    Integer.parseInt(profile.getProperty("motionBlur.samples", Integer.toString(value.samples()))),
                    Boolean.parseBoolean(profile.getProperty("motionBlur.depth", Boolean.toString(value.depth()))),
                    Boolean.parseBoolean(profile.getProperty("motionBlur.centered", Boolean.toString(value.centered()))),
                    Boolean.parseBoolean(profile.getProperty("motionBlur.thirdPerson", Boolean.toString(value.thirdPerson()))),
                    Boolean.parseBoolean(profile.getProperty("motionBlur.refreshCompensation", Boolean.toString(value.refreshCompensation())))));
        } catch (IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not apply Motion Blur profile settings", error);
            return false;
        }
    }
}
