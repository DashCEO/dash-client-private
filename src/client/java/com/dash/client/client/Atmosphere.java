package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.SkyRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType;
import org.slf4j.Logger;

public final class Atmosphere {
    enum Mode { LIGHTING, COSMIC_SKY, SUNSET }

    private static final Mode[] MODES = Mode.values();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final float[] INTENSITY = {.72F, 1.0F, .78F};
    private static final float[] DETAIL = {.37F, .80F, .52F};
    private static final int STORM_SKY = 0xFF222B3B;
    private static final int STORM_FOG = 0xFF505E71;
    private static final int STORM_FLASH = 0xFFB7D9FF;
    private static final int STORM_GLOW = 0xFFCEDFFF;
    private static final int COSMIC_ZENITH = 0xFF160A2D;
    private static final int COSMIC_HORIZON = 0xFF7938AA;
    private static final int COSMIC_GLOW = 0xFFEF83FF;
    private static Mode selected = Mode.COSMIC_SKY;
    private static boolean enabled;
    private static boolean dirty;
    private static long lastModeChange = System.nanoTime() - 1_000_000_000L;
    private static long burstOrigin = System.nanoTime();
    private static final float[] FROM = new float[MODES.length];
    private static Mode transitionTarget;
    private static long transitionStarted = System.nanoTime();
    private static int commandMode = -1;
    private static boolean forcedSkyDuringFade;
    private static float skyFrom = 1;
    private static long skyTransitionStarted = System.nanoTime();

    private Atmosphere() {}

    static void registerCommands() {
        ClientSendMessageEvents.ALLOW_COMMAND.register(Atmosphere::allowCommand);
    }

    static boolean allowCommand(String command) {
        String[] arguments = command.strip().split("\\s+");
        if (!arguments[0].equalsIgnoreCase("atmosphere")) return true;
        Minecraft client = Minecraft.getInstance();
        if (SaveMode.isPaused()) {
            message(client, DashLanguage.text("Dash зараз на паузі.", "Dash сейчас на паузе.", "Dash is paused."));
            return false;
        }
        if (arguments.length != 2 || !arguments[1].matches("[0-3]")) {
            message(client, DashLanguage.text("Використовуй /atmosphere 0, 1, 2 або 3.",
                    "Используй /atmosphere 0, 1, 2 или 3.", "Use /atmosphere 0, 1, 2 or 3."));
            return false;
        }
        setCommandMode(Integer.parseInt(arguments[1]));
        String name = switch (commandMode) {
            case 1 -> "Lighting";
            case 2 -> "Cosmic Sky";
            case 3 -> "Sunset";
            default -> "Minecraft";
        };
        message(client, "Atmosphere · " + name);
        return false;
    }

    private static void message(Minecraft client, String value) {
        client.gui.getChat().addMessage(Component.literal("[Dash] " + value));
    }

    static void setCommandMode(int mode) {
        if (mode < 0 || mode > 3) throw new IllegalArgumentException("Atmosphere mode must be 0–3");
        if (commandMode == mode) return;
        forcedSkyDuringFade = forcesCustomSky();
        skyFrom = customSkyOpacity();
        skyTransitionStarted = System.nanoTime();
        commandMode = mode;
        setMode(mode == 0 ? null : MODES[mode - 1]);
    }

    /** Runtime command overrides leave the user's saved graphics preferences intact. */
    public static boolean forcesCustomSky() {
        return commandMode > 0 || forcedSkyDuringFade && customSkyOpacity() > .001F;
    }

    public static float customSkyOpacity() {
        float destination = commandMode == 0 ? 0 : 1;
        return Mth.lerp(smooth((System.nanoTime() - skyTransitionStarted) / 650_000_000F), skyFrom, destination);
    }

    public static float modeWeight(int mode) {
        if (SaveMode.isPaused() || mode < 0 || mode >= FROM.length) return 0;
        float progress = smooth((System.nanoTime() - transitionStarted) / 650_000_000F);
        return Mth.lerp(progress, FROM[mode], transitionTarget != null && transitionTarget.ordinal() == mode ? 1 : 0);
    }

    private static void startTransition(Mode target) {
        for (Mode mode : MODES) FROM[mode.ordinal()] = modeWeight(mode.ordinal());
        transitionTarget = target;
        transitionStarted = System.nanoTime();
        lastModeChange = transitionStarted;
    }

    private static void setMode(Mode mode) {
        startTransition(mode);
        if (mode != null) selected = mode;
        enabled = mode != null;
        boolean cosmic = mode == Mode.COSMIC_SKY;
        if (HudSettings.cosmicSky() != cosmic) HudSettings.toggleCosmicSky();
        burstOrigin = System.nanoTime();
        HudSettings.save();
        dirty = true;
        save();
    }

    static void initialize() {
        Path config = configFile();
        if (!Files.isRegularFile(config)) {
            transitionTarget = isEnabled() ? selected : null;
            transitionStarted = System.nanoTime() - 650_000_000L;
            return;
        }
        Properties properties = new Properties();
        try (var input = Files.newBufferedReader(config)) {
            properties.load(input);
            try {
                selected = Mode.valueOf(properties.getProperty("mode", Mode.COSMIC_SKY.name()));
            } catch (IllegalArgumentException ignored) {
                selected = Mode.COSMIC_SKY;
            }
            enabled = Boolean.parseBoolean(properties.getProperty("enabled", "false"));
            for (Mode mode : MODES) {
                int index = mode.ordinal();
                INTENSITY[index] = read(properties, mode.name() + ".intensity", INTENSITY[index]);
                DETAIL[index] = read(properties, mode.name() + ".detail", DETAIL[index]);
            }
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read Dash atmosphere settings", exception);
        }
        transitionTarget = isEnabled() ? selected : null;
        transitionStarted = System.nanoTime() - 650_000_000L;
    }

    static void save() {
        if (!dirty) return;
        Properties properties = new Properties();
        properties.setProperty("mode", selected.name());
        properties.setProperty("enabled", Boolean.toString(enabled));
        for (Mode mode : MODES) {
            properties.setProperty(mode.name() + ".intensity", Float.toString(intensity(mode)));
            properties.setProperty(mode.name() + ".detail", Float.toString(detail(mode)));
        }
        Path config = configFile();
        Path temporary = null;
        try {
            Files.createDirectories(config.getParent());
            temporary = Files.createTempFile(config.getParent(), "dash-atmosphere-", ".tmp");
            try (var output = Files.newBufferedWriter(temporary)) {
                properties.store(output, "Dash Atmosphere");
            }
            try {
                Files.move(temporary, config, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, config, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException exception) {
            LOGGER.warn("Could not save Dash atmosphere settings", exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.debug("Could not remove temporary Dash atmosphere settings", exception);
                }
            }
        }
    }

    static Mode selected() { return selected; }

    static boolean isEnabled() {
        return selected == Mode.COSMIC_SKY ? HudSettings.cosmicSky() : enabled;
    }

    static boolean isModeEnabled(Mode mode) {
        return selected == mode && isEnabled();
    }

    static void toggle() { toggleMode(selected); }

    static void toggleMode(Mode mode) {
        boolean nextEnabled = !isModeEnabled(mode);
        skyFrom = customSkyOpacity();
        skyTransitionStarted = System.nanoTime();
        commandMode = -1;
        forcedSkyDuringFade = false;
        selected = mode;
        setMode(nextEnabled ? mode : null);
    }

    static float intensity(Mode mode) { return INTENSITY[mode.ordinal()]; }
    static float detail(Mode mode) { return DETAIL[mode.ordinal()]; }

    static void setIntensity(Mode mode, float value) {
        INTENSITY[mode.ordinal()] = Mth.clamp(value, 0F, 1F);
        dirty = true;
    }

    static void setDetail(Mode mode, float value) {
        DETAIL[mode.ordinal()] = Mth.clamp(value, 0F, 1F);
        if (mode == Mode.LIGHTING) burstOrigin = System.nanoTime();
        dirty = true;
    }

    public static boolean isLighting(ClientLevel level) {
        return activeMode(level) == Mode.LIGHTING;
    }

    static Mode activeMode(ClientLevel level) {
        return !SaveMode.isPaused() && level != null && isEnabled()
                && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD ? selected : null;
    }

    public static long pulseIndex(long timeNanos) {
        return elapsed(timeNanos) / burstPeriod();
    }

    static long burstKey(long timeNanos) {
        return burstOrigin + pulseIndex(timeNanos) * burstPeriod();
    }

    public static float flash(long timeNanos) {
        if (Minecraft.getInstance().options.hideLightningFlash().get()) return 0F;
        float time = (elapsed(timeNanos) % burstPeriod()) / 1_000_000_000F;
        float delay = .38F + noise(pulseIndex(timeNanos)) * .62F;
        float strike = envelope(time - delay, .055F, .25F);
        float echo = .47F * envelope(time - delay - .29F, .055F, .42F);
        return Math.max(strike, echo) * intensity(Mode.LIGHTING) * fade(timeNanos);
    }

    public static void applySky(ClientLevel level, SkyRenderState state) {
        if (!affects(level)) return;
        for (Mode mode : MODES) applySkyMode(state, mode);
    }

    private static void applySkyMode(SkyRenderState state, Mode mode) {
        long now = System.nanoTime();
        float weight = modeWeight(mode.ordinal());
        float amount = weight * paletteStrength(mode);
        if (amount <= 0.0001F) return;
        float rain = state.rainBrightness;
        switch (mode) {
            case LIGHTING -> {
                float flash = flash(now);
                state.skyColor = blend(amount, state.skyColor, blend(flash * .86F, STORM_SKY, STORM_FLASH));
                state.starBrightness *= 1F - amount;
                state.sunriseAndSunsetColor = blend(amount, state.sunriseAndSunsetColor,
                        alpha(26F + flash * 115F, STORM_GLOW));
                state.rainBrightness = rain * (1F - amount * .74F);
            }
            case COSMIC_SKY -> {
                state.skyColor = blend(amount, state.skyColor, COSMIC_ZENITH);
                state.starBrightness = Mth.lerp(weight, state.starBrightness,
                        rain * Mth.lerp(detail(mode), .30F, 1.02F));
                state.sunriseAndSunsetColor = blend(amount, state.sunriseAndSunsetColor, alpha(185F * rain, COSMIC_GLOW));
            }
            case SUNSET -> {
                float evening = sunsetPhase(now);
                state.skyColor = blend(amount, state.skyColor, blend(evening, 0xFF69446D, 0xFF322F61));
                state.sunriseAndSunsetColor = blend(amount, state.sunriseAndSunsetColor,
                        alpha((220F - evening * 36F) * rain, blend(evening, 0xFFFFAA62, 0xFFFA786B)));
                state.sunAngle = angularLerp(weight, state.sunAngle, 1.42F + evening * .14F);
                state.starBrightness = Mth.lerp(amount, state.starBrightness, evening * .18F * rain);
            }
        }
    }

    public static int fogColor(ClientLevel level, int original) {
        if (!affects(level)) return original;
        long now = System.nanoTime();
        int color = original;
        for (Mode mode : MODES) {
            int target = switch (mode) {
                case LIGHTING -> blend(flash(now) * .72F, STORM_FOG, STORM_FLASH);
                case COSMIC_SKY -> COSMIC_HORIZON;
                case SUNSET -> blend(sunsetPhase(now), 0xFFE48B69, 0xFFB66583);
            };
            color = blend(modeWeight(mode.ordinal()) * paletteStrength(mode), color, target);
        }
        return color;
    }

    public static int cloudColor(ClientLevel level, int original) {
        if (!affects(level)) return original;
        long now = System.nanoTime();
        int result = blend(modeWeight(0) * .88F, original, blend(flash(now) * .90F, 0xFF4C5769, STORM_GLOW));
        return blend(modeWeight(2) * intensity(Mode.SUNSET), result,
                blend(sunsetPhase(now), 0xFFFFC995, 0xFFCC8290));
    }

    public static float skyLight(ClientLevel level, float original) {
        if (!affects(level)) return original;
        long now = System.nanoTime();
        float result = original * (1F - modeWeight(0) * intensity(Mode.LIGHTING) * .39F);
        result = Mth.lerp(flash(now) * modeWeight(0) * .78F, result, Math.max(1.1F, original));
        return result * (1F - modeWeight(2) * intensity(Mode.SUNSET) * (.15F + .22F * sunsetPhase(now)));
    }

    public static int skyLightTint(ClientLevel level) {
        if (!affects(level)) return 0xFFFFFF;
        long now = System.nanoTime();
        int result = blend(modeWeight(0) * intensity(Mode.LIGHTING) * .76F, 0xFFFFFFFF,
                blend(flash(now) * .62F, 0xFF9DB8DF, 0xFFD0E2FF));
        return blend(modeWeight(2) * intensity(Mode.SUNSET), result, blend(sunsetPhase(now), 0xFFFFC982, 0xFFFFA885));
    }

    private static boolean affects(ClientLevel level) {
        return !SaveMode.isPaused() && level != null && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD;
    }

    static void render(WorldRenderContext context) { AtmosphereEffects.render(context); }

    static float fade(long now) { return smooth((now - lastModeChange) / 650_000_000F); }

    static float periodSeconds() { return Mth.lerp(detail(Mode.LIGHTING), 11F, 3.5F); }

    static float sunsetPhase(long now) {
        double speed = .32 + detail(Mode.SUNSET) * 1.62;
        return (float) (.5 - .5 * Math.cos(elapsed(now) / 1_000_000_000D * .10 * speed));
    }

    static float noise(long value) {
        value = (value ^ value >>> 30) * 0xbf58476d1ce4e5b9L;
        value = (value ^ value >>> 27) * 0x94d049bb133111ebL;
        return ((value ^ value >>> 31) >>> 40) / 16777216F;
    }

    static int alpha(float alpha, int rgb) {
        return Mth.clamp(Math.round(alpha), 0, 255) << 24 | rgb & 0xFFFFFF;
    }

    private static long burstPeriod() { return (long) (periodSeconds() * 1_000_000_000D); }
    private static long elapsed(long now) { return Math.max(0L, now - burstOrigin); }

    private static float paletteStrength(Mode mode) {
        return mode == Mode.LIGHTING ? .38F + .62F * intensity(mode) : intensity(mode);
    }

    private static float envelope(float elapsed, float rise, float fall) {
        return smooth(elapsed / rise) * (1F - smooth((elapsed - rise) / fall));
    }

    private static float smooth(float value) {
        float x = Mth.clamp(value, 0F, 1F);
        return x * x * (3F - 2F * x);
    }

    private static int blend(float value, int start, int end) {
        return ARGB.srgbLerp(Mth.clamp(value, 0F, 1F), start, end);
    }

    private static float angularLerp(float amount, float start, float end) {
        float delta = (float) Math.IEEEremainder(end - start, Math.TAU);
        return start + amount * delta;
    }

    private static float read(Properties properties, String key, float fallback) {
        try {
            float value = Float.parseFloat(properties.getProperty(key, Float.toString(fallback)));
            return Float.isFinite(value) ? Mth.clamp(value, 0F, 1F) : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-atmosphere.properties");
    }
}
