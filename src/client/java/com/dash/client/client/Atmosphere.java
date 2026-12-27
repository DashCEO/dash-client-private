package com.dash.client.client;

import com.mojang.logging.LogUtils;
import com.dash.client.client.render.sky.DashSkyRenderer;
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
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.SkyRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.slf4j.Logger;

public final class Atmosphere {
    // The first three ordinals are part of both the command and shader ABI.
    enum Mode { LIGHTING, COSMIC_SKY, SUNSET, SUNRISE, MIDNIGHT }

    public enum Parameter {
        SKY(1F, 1F), CLOUD(.65F, .25F), FOG(.55F, .40F), COLOR(.85F, .90F),
        TRANSITION(1.2F, 1.2F), STARS(0, .85F), CLOUD_WARMTH(.80F, 0), LIGHTING_WARMTH(.70F, 0);

        private float sunrise, midnight;

        Parameter(float sunrise, float midnight) {
            this.sunrise = sunrise;
            this.midnight = midnight;
        }

        public float sunrise() { return sunrise; }
        public float midnight() { return midnight; }

        boolean available(Mode mode) {
            return (mode == Mode.SUNRISE && this != STARS)
                    || (mode == Mode.MIDNIGHT && this != CLOUD_WARMTH && this != LIGHTING_WARMTH);
        }

        float clamp(float value) {
            return this == TRANSITION ? Mth.clamp(value, .2F, 5F) : Mth.clamp(value, 0F, 1F);
        }
    }

    private static final Mode[] MODES = Mode.values();
    private static final Parameter[] PARAMETERS = Parameter.values();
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
    private static boolean wetWorld;
    private static boolean dirty;
    private static long burstOrigin = System.nanoTime();
    private static final float[] FROM = new float[MODES.length];
    private static final float[] WEIGHTS = new float[MODES.length];
    public static final float DAWN_ANGLE = (float) Math.toRadians(-86D);
    private static final int DAWN_FOG = 0xFFD9B4AE;
    private static final int NIGHT_FOG = 0xFF233769;
    private static Mode transitionTarget;
    private static long transitionStarted;
    private static long transitionDuration = 650_000_000L;
    private static float transitionProgress = 1;
    private static boolean vanillaSky;
    private static boolean wasPaused;
    private static boolean refreshLight;
    private static float skyFrom = 1;
    private static float skyOpacity = 1;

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
        if (arguments.length != 2 || !arguments[1].matches("[0-5]")) {
            message(client, DashLanguage.text("Використовуй /atmosphere 0–5.",
                    "Используй /atmosphere 0–5.", "Use /atmosphere 0–5."));
            return false;
        }
        int commandMode = Integer.parseInt(arguments[1]);
        setCommandMode(commandMode);
        String name = switch (commandMode) {
            case 1 -> "Lighting";
            case 2 -> "Cosmic Sky";
            case 3 -> "Sunset";
            case 4 -> "Sunrise";
            case 5 -> "Midnight";
            default -> "Minecraft";
        };
        message(client, "Atmosphere · " + name);
        return false;
    }

    private static void message(Minecraft client, String value) {
        client.gui.getChat().addMessage(Component.literal("[Dash] " + value));
    }

    static void setCommandMode(int mode) {
        if (mode < 0 || mode > MODES.length) throw new IllegalArgumentException("Atmosphere mode must be 0–5");
        if (mode == 0 ? vanillaSky : isModeEnabled(MODES[mode - 1])) return;
        setMode(mode == 0 ? selected : MODES[mode - 1], mode != 0, mode == 0);
    }

    /** An explicit Off fades to Minecraft while leaving the graphics preferences intact. */
    public static boolean forcesCustomSky() {
        return transitionTarget != null || vanillaSky && skyOpacity > .001F;
    }

    public static float customSkyOpacity() {
        return skyOpacity;
    }

    public static float modeWeight(int mode) {
        return mode < 0 || mode >= WEIGHTS.length || SaveMode.isPaused() ? 0 : WEIGHTS[mode];
    }

    /** The pack blend uses the transition weight once, without a second global fade. */
    public static float packStrength(int mode) {
        return mode >= 0 && mode < INTENSITY.length ? modeWeight(mode) * INTENSITY[mode] : 0F;
    }

    // LightTexture is the first consumer in GameRenderer.renderLevel. Use this same
    // sample for fog, lightmap, sky, cloud volume and shadows for the entire frame.
    public static boolean beginFrame() {
        boolean paused = SaveMode.isPaused();
        boolean update = refreshLight || paused != wasPaused;
        refreshLight = false;
        wasPaused = paused;
        if (transitionProgress < 1) {
            transitionProgress = fade(System.nanoTime());
            for (Mode mode : MODES) {
                int i = mode.ordinal();
                WEIGHTS[i] = Mth.lerp(transitionProgress, FROM[i], mode == transitionTarget ? 1F : 0F);
            }
            skyOpacity = Mth.lerp(transitionProgress, skyFrom, vanillaSky ? 0F : 1F);
            update = true;
        }
        return update;
    }

    private static void setMode(Mode mode, boolean active, boolean vanilla) {
        // Resume from the last rendered mixture, including interrupted fades.
        System.arraycopy(WEIGHTS, 0, FROM, 0, FROM.length);
        skyFrom = transitionTarget == null && !vanillaSky && DashSkyRenderer.shaderPackActive()
                ? 0F : skyOpacity;
        Mode timing = active ? mode : selected;
        transitionDuration = Parameter.TRANSITION.available(timing)
                ? (long) (value(timing, Parameter.TRANSITION) * 1_000_000_000D) : 650_000_000L;
        transitionStarted = System.nanoTime();
        transitionProgress = 0;
        transitionTarget = active ? mode : null;
        vanillaSky = !active && vanilla;
        selected = mode;
        enabled = active;
        boolean cosmic = active && mode == Mode.COSMIC_SKY;
        if (HudSettings.cosmicSky() != cosmic) HudSettings.toggleCosmicSky();
        if (active && (mode == Mode.LIGHTING || mode == Mode.SUNSET)) burstOrigin = transitionStarted;
        HudSettings.save();
        dirty = true;
        save();
    }

    static void initialize() {
        Path config = configFile();
        Properties properties = new Properties();
        if (Files.isRegularFile(config)) try (var input = Files.newBufferedReader(config)) {
            properties.load(input);
            selected = readMode(properties.getProperty("mode"));
            enabled = Boolean.parseBoolean(properties.getProperty("enabled", "false"));
            vanillaSky = !isEnabled() && Boolean.parseBoolean(properties.getProperty("vanillaSky", "false"));
            readParameters(properties, "");
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read Dash atmosphere settings", exception);
        }
        transitionTarget = isEnabled() ? selected : null;
        for (Mode mode : MODES) WEIGHTS[mode.ordinal()] = mode == transitionTarget ? 1F : 0F;
        transitionProgress = 1;
        transitionStarted = System.nanoTime() - transitionDuration;
        skyOpacity = vanillaSky ? 0 : 1;
        refreshLight = true;
    }

    private static Mode readMode(String name) {
        for (Mode mode : MODES) if (mode.name().equals(name)) return mode;
        return Mode.COSMIC_SKY;
    }

    static void captureProfile(Properties profile) {
        writeParameters(profile, "atmosphere.");
    }

    static void applyProfile(Properties profile) {
        if (!profile.containsKey("atmosphere.mode")) {
            // Older profiles store Cosmic Sky in the HUD. Applying that flag can
            // change isEnabled() before the module toggler sees the old state.
            if (profile.containsKey("hud.cosmicSky")) {
                boolean cosmic = HudSettings.cosmicSky();
                if (cosmic != (transitionTarget == Mode.COSMIC_SKY)) {
                    setMode(Mode.COSMIC_SKY, cosmic, !cosmic);
                }
            }
            return;
        }
        readParameters(profile, "atmosphere.");
        setMode(readMode(profile.getProperty("atmosphere.mode")),
                Boolean.parseBoolean(profile.getProperty("atmosphere.enabled")),
                Boolean.parseBoolean(profile.getProperty("atmosphere.vanillaSky", "true")));
    }

    private static void readParameters(Properties properties, String prefix) {
        wetWorld = Boolean.parseBoolean(properties.getProperty(prefix + "wetWorld", "false"));
        for (Mode mode : MODES) {
            String base = prefix + mode.name() + ".";
            if (Parameter.SKY.available(mode)) {
                for (Parameter p : PARAMETERS) if (p.available(mode)) {
                    float v = read(properties, base + p.name(), value(mode, p));
                    if (mode == Mode.SUNRISE) p.sunrise = p.clamp(v);
                    else p.midnight = p.clamp(v);
                }
            } else {
                INTENSITY[mode.ordinal()] = Mth.clamp(read(properties, base + "intensity", intensity(mode)), 0F, 1F);
                DETAIL[mode.ordinal()] = Mth.clamp(read(properties, base + "detail", detail(mode)), 0F, 1F);
            }
        }
    }

    private static void writeParameters(Properties properties, String prefix) {
        properties.setProperty(prefix + "mode", selected.name());
        properties.setProperty(prefix + "enabled", Boolean.toString(isEnabled()));
        properties.setProperty(prefix + "vanillaSky", Boolean.toString(vanillaSky));
        properties.setProperty(prefix + "wetWorld", Boolean.toString(wetWorld));
        for (Mode mode : MODES) {
            String base = prefix + mode.name() + ".";
            if (Parameter.SKY.available(mode)) {
                for (Parameter p : PARAMETERS) if (p.available(mode))
                    properties.setProperty(base + p.name(), Float.toString(value(mode, p)));
            } else {
                properties.setProperty(base + "intensity", Float.toString(intensity(mode)));
                properties.setProperty(base + "detail", Float.toString(detail(mode)));
            }
        }
    }

    static void save() {
        if (!dirty) return;
        Properties properties = new Properties();
        writeParameters(properties, "");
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

    // Surface treatment is independent of the sky preset, including the Iris sky.
    static boolean wetWorld() { return wetWorld; }

    static boolean setWetWorld(boolean value) {
        if (wetWorld == value && !dirty) return true;
        wetWorld = value;
        dirty = true;
        save();
        return !dirty;
    }

    static boolean isEnabled() {
        return selected == Mode.COSMIC_SKY ? HudSettings.cosmicSky() : enabled;
    }

    static boolean isModeEnabled(Mode mode) {
        return selected == mode && isEnabled();
    }

    static void toggle() { toggleMode(selected); }

    static void toggleMode(Mode mode) {
        boolean nextEnabled = !isModeEnabled(mode);
        setMode(mode, nextEnabled, !nextEnabled);
    }

    static float value(Mode mode, Parameter p) {
        if (!p.available(mode)) throw new IllegalArgumentException(p + " is unavailable in " + mode);
        return mode == Mode.SUNRISE ? p.sunrise : p.midnight;
    }

    static void setValue(Mode mode, Parameter p, float value) {
        if (!Float.isFinite(value) || !p.available(mode)) return;
        if (mode == Mode.SUNRISE) p.sunrise = p.clamp(value);
        else p.midnight = p.clamp(value);
        refreshLight = true;
        dirty = true;
    }

    static float intensity(Mode mode) {
        return Parameter.SKY.available(mode) ? value(mode, Parameter.SKY) : INTENSITY[mode.ordinal()];
    }

    static float detail(Mode mode) {
        return Parameter.CLOUD.available(mode) ? value(mode, Parameter.CLOUD) : DETAIL[mode.ordinal()];
    }

    static void setIntensity(Mode mode, float value) {
        if (Parameter.SKY.available(mode)) { setValue(mode, Parameter.SKY, value); return; }
        INTENSITY[mode.ordinal()] = Mth.clamp(value, 0F, 1F);
        dirty = true;
    }

    static void setDetail(Mode mode, float value) {
        if (Parameter.CLOUD.available(mode)) { setValue(mode, Parameter.CLOUD, value); return; }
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
        // The two procedural presets use their own visual sun. Leave the original
        // sky untouched so the vanilla pass beneath a fade always has the real time.
        applySkyMode(state, Mode.LIGHTING);
        applySkyMode(state, Mode.COSMIC_SKY);
        applySkyMode(state, Mode.SUNSET);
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
            float weight = WEIGHTS[mode.ordinal()];
            if (weight == 0 || Parameter.FOG.available(mode)) continue;
            int target = switch (mode) {
                case LIGHTING -> blend(flash(now) * .72F, STORM_FOG, STORM_FLASH);
                case COSMIC_SKY -> COSMIC_HORIZON;
                case SUNSET -> blend(sunsetPhase(now), 0xFFE48B69, 0xFFB66583);
                default -> original;
            };
            color = blend(weight * paletteStrength(mode), color, target);
        }
        // A bright daytime fog colour behind a dark night sky exposes the chunk edge.
        // The fog slider controls the depth of the haze, including its near plane.
        float dawn = sunriseWeight(), night = midnightWeight();
        if (dawn + night == 0) return color;
        int dawnFog = blend(Parameter.COLOR.sunrise, 0xFFBFB5B4, DAWN_FOG);
        int nightFog = blend(Parameter.COLOR.midnight, 0xFF373E4B, NIGHT_FOG);
        int tint = blendPresets(color, dawnFog, nightFog, dawn, night);
        float weather = 1F - .28F * level.getRainLevel(1) - .22F * level.getThunderLevel(1);
        return blend((1 - weather) * (dawn + night), tint, 0xFF1D2739);
    }

    public static float sunriseWeight() { return modeWeight(Mode.SUNRISE.ordinal()); }
    public static float midnightWeight() { return modeWeight(Mode.MIDNIGHT.ordinal()); }

    // Iris consumes visual time and solar rotation through separate uniforms. Keep the
    // light direction, shadow map and sky in phase without touching the level clock.
    private static float shaderDayPhase(float currentDegrees) {
        float dawn = sunriseWeight(), night = midnightWeight();
        float cosmic = modeWeight(Mode.COSMIC_SKY.ordinal());
        float evening = modeWeight(Mode.SUNSET.ordinal());
        float total = dawn + night + cosmic + evening;
        if (total <= .0001F || !affects(Minecraft.getInstance().level)) return currentDegrees;
        // Express sunrise just beyond a full revolution so night -> dawn crosses zero.
        float target = (364F * dawn + 270F * (night + cosmic)
                + (171.36F + 8.02F * sunsetPhase(System.nanoTime())) * evening) / total;
        float result = currentDegrees + Mth.wrapDegrees(target - currentDegrees) * Math.min(total, 1F);
        return result - 360F * (float) Math.floor(result / 360F);
    }

    public static float shaderCelestialAngle(float original, boolean sun) {
        float offset = sun ? 90F : -90F;
        float phase = shaderDayPhase(original + offset);
        if (phase == original + offset) return original;
        float angle = phase - offset;
        return angle - 360F * (float) Math.floor(angle / 360F);
    }

    public static int shaderDayTime(int original) {
        float angle = original * (360F / 24000F);
        float phase = shaderDayPhase(angle);
        return phase == angle ? original : Math.round(phase * (24000F / 360F)) % 24000;
    }

    public static float fogIntensity() {
        return sunriseWeight() * Parameter.FOG.sunrise + midnightWeight() * Parameter.FOG.midnight;
    }

    public static void applyHaze(ClientLevel level, FogData data, float distance) {
        if (!affects(level) || !Float.isFinite(distance) || distance <= 0) return;
        float amount = fogIntensity();
        if (amount <= 0) return;
        // Bound the additional haze to visible terrain. Min preserves the stronger
        // vanilla limits in rain or in biomes with their own local fog.
        float depth = Mth.clamp(distance, 64F, 200F);
        float night = midnightWeight();
        float near = Mth.lerp(smooth(Math.min(1, amount * (2F + .5F * night))), distance, 6F - night * 3F);
        float far = depth * ((.54F - night * .21F) / amount);
        data.environmentalStart = Math.min(data.environmentalStart, near);
        data.environmentalEnd = Math.min(data.environmentalEnd, Math.max(near + 1F, far));
    }

    public static int cloudColor(ClientLevel level, int original) {
        if (!affects(level)) return original;
        long now = System.nanoTime();
        int result = original;
        if (modeWeight(0) > 0) result = blend(modeWeight(0) * .88F, original, blend(flash(now) * .90F, 0xFF4C5769, STORM_GLOW));
        if (modeWeight(2) > 0) result = blend(modeWeight(2) * intensity(Mode.SUNSET), result,
                    blend(sunsetPhase(now), 0xFFFFC995, 0xFFCC8290));
        float dawn = sunriseWeight(), night = midnightWeight();
        if (dawn + night == 0) return result;
        int tint = blendPresets(result, blend(Parameter.CLOUD_WARMTH.sunrise, 0xFFBBB2AE, 0xFFE6AB91),
                0xFF25335E, dawn, night);
        return alpha(ARGB.alpha(result) * cloudVisibility(), tint);
    }

    public static float cloudVisibility() {
        return Mth.clamp(1F - sunriseWeight() * (1F - Parameter.CLOUD.sunrise)
                - midnightWeight() * (1F - Parameter.CLOUD.midnight), 0F, 1F);
    }

    public static float skyLight(ClientLevel level, float original) {
        if (!affects(level)) return original;
        long now = System.nanoTime();
        float result = original * (1F - modeWeight(0) * intensity(Mode.LIGHTING) * .39F);
        if (modeWeight(0) > 0) result = Mth.lerp(flash(now) * modeWeight(0) * .78F, result, Math.max(1.1F, original));
        if (modeWeight(2) > 0) result *= 1F - modeWeight(2) * intensity(Mode.SUNSET) * (.15F + .22F * sunsetPhase(now));
        float dawn = sunriseWeight(), night = midnightWeight();
        if (dawn + night == 0) return result;
        float weather = 1F - .30F * level.getRainLevel(1) - .18F * level.getThunderLevel(1);
        return result * (1F - dawn - night) + weather * (.75F * dawn + .32F * night);
    }

    public static Vector3fc skyLightColor(ClientLevel level, Vector3fc original, Vector3f output) {
        if (!affects(level)) return original;
        float dawn = sunriseWeight(), night = midnightWeight();
        if (dawn + night == 0 && modeWeight(0) == 0 && modeWeight(2) == 0) return original;
        long now = System.nanoTime();
        int tint = 0xFFFFFFFF;
        if (modeWeight(0) > 0) tint = blend(modeWeight(0) * intensity(Mode.LIGHTING) * .76F,
                tint, blend(flash(now) * .62F, 0xFF9DB8DF, 0xFFD0E2FF));
        if (modeWeight(2) > 0) tint = blend(modeWeight(2) * intensity(Mode.SUNSET), tint,
                blend(sunsetPhase(now), 0xFFFFC982, 0xFFFFA885));
        output.set(original).mul(ARGB.red(tint) / 255F, ARGB.green(tint) / 255F, ARGB.blue(tint) / 255F);
        // Replace only the sky contribution, keeping the torch and night-vision paths intact.
        float warm = Parameter.LIGHTING_WARMTH.sunrise * Parameter.COLOR.sunrise;
        float cool = Parameter.COLOR.midnight;
        return output.mul(Math.max(0F, 1 - dawn - night))
                .add(dawn + night * (1F - .96F * cool),
                     dawn * (1F - .23F * warm) + night * (1F - .74F * cool),
                     dawn * (1F - .36F * warm) + night);
    }

    private static boolean affects(ClientLevel level) {
        return !SaveMode.isPaused() && level != null && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD;
    }

    static void render(WorldRenderContext context) { AtmosphereEffects.render(context); }

    static float fade(long now) { return smooth((now - transitionStarted) / (float) transitionDuration); }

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

    private static int blendPresets(int base, int dayColor, int nightColor, float day, float night) {
        return blend(day + night, base, blend(night / (day + night), dayColor, nightColor));
    }

    private static float angularLerp(float amount, float start, float end) {
        float delta = (float) Math.IEEEremainder(end - start, Math.TAU);
        return start + amount * delta;
    }

    private static float read(Properties properties, String key, float fallback) {
        try {
            float value = Float.parseFloat(properties.getProperty(key, Float.toString(fallback)));
            return Float.isFinite(value) ? value : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-atmosphere.properties");
    }
}
