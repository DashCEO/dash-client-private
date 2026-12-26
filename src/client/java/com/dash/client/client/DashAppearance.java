package com.dash.client.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.slf4j.Logger;

/** Local preferences for the Dash surfaces. The game renderer and resource-pack settings have their own options. */
final class DashAppearance {
    static final int MENU_ACCENT = 0xFF3358D4;
    static final int MENU_PINK = 0xFFF48BC4;
    static final int MENU_ICE = 0xFF8DDCF5;
    static final int MENU_VIOLET = 0xFFB39AF7;
    static final int MENU_SURFACE = 0xFF101113;
    static final int MENU_CONTROL = 0xFF191A1D;
    static final int MENU_BORDER = 0xFF2A2C30;
    private static final int MENU_BASE = 0xFF090A0C;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern THEME_NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} _-]{1,32}");
    private static final String PROFILE_KEY = "appearance.dash";
    private static final int MAX_THEMES = 24;
    private static final int MAX_FAVORITES = 128;
    private static final long MAX_FILE_BYTES = 160 * 1024;
    private static final Metric[] METRICS = Metric.values();
    private static final float[] metrics = defaultMetrics();
    private static final Map<String, Theme> themes = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private static final Set<String> favorites = new LinkedHashSet<>();
    private static int accentOverride;
    private static int backgroundOverride;
    private static boolean glass = true;
    private static boolean dirty;
    private static int fromAccent;
    private static int toAccent;
    private static long accentChangedAt;
    private static int fromMenuAccent;
    private static int toMenuAccent;
    private static long menuAccentChangedAt;
    private static int gradientSecond = 0xFF7855D9;
    private static int fromGradientSecond, toGradientSecond;
    private static long gradientSecondChangedAt;
    private static ColorPreset selectedColorPreset = ColorPreset.BLUE;
    private static GradientDirection gradientDirection = GradientDirection.HORIZONTAL;
    private static boolean gradientEnabled;
    private static float themeIntensity = .18F;
    private static float gradientIntensity = 1F;
    private static float fromGradientMix, toGradientMix;
    private static long gradientMixChangedAt;
    private static GradientDirection previousDirection = GradientDirection.HORIZONTAL;
    private static long directionChangedAt;
    private static boolean styleInitialized;

    enum GradientDirection {
        HORIZONTAL("Horizontal"), VERTICAL("Vertical"), DIAGONAL("Diagonal"), RADIAL("Radial");
        final String label;
        GradientDirection(String label) { this.label = label; }
    }
    enum ColorPreset {
        BLUE("Blue", 0xFF3358D4), PURPLE("Purple", 0xFF7855D9), RED("Red", 0xFFD84B54),
        GREEN("Green", 0xFF38A66E), CYAN("Cyan", 0xFF48BED8), PINK("Pink", 0xFFE06C9C),
        ORANGE("Orange", 0xFFEC913D), YELLOW("Yellow", 0xFFE8C442), WHITE("White", 0xFFF2F2F2),
        CUSTOM("Custom", 0);
        final String label; final int color;
        ColorPreset(String label, int color) { this.label = label; this.color = color; }
    }
    enum GradientPreset {
        BLUE_PURPLE("Blue → Purple", ColorPreset.BLUE.color, ColorPreset.PURPLE.color),
        CYAN_BLUE("Cyan → Blue", ColorPreset.CYAN.color, ColorPreset.BLUE.color),
        PINK_PURPLE("Pink → Purple", ColorPreset.PINK.color, ColorPreset.PURPLE.color),
        RED_ORANGE("Red → Orange", ColorPreset.RED.color, ColorPreset.ORANGE.color),
        GREEN_CYAN("Green → Cyan", ColorPreset.GREEN.color, ColorPreset.CYAN.color),
        ORANGE_YELLOW("Orange → Yellow", ColorPreset.ORANGE.color, ColorPreset.YELLOW.color),
        PURPLE_BLUE("Purple → Blue", ColorPreset.PURPLE.color, ColorPreset.BLUE.color);
        final String label; final int first, second;
        GradientPreset(String label, int first, int second) { this.label = label; this.first = first; this.second = second; }
    }

    private DashAppearance() {}

    enum Metric {
        OPACITY("Прозорість панелі", "Прозрачность панели", "Panel opacity", .30F, 1.0F, .94F),
        RADIUS("Радіус кутів", "Радиус углов", "Corner radius", 0.0F, 22.0F, 11.0F),
        UI_SCALE("Масштаб меню", "Масштаб меню", "UI scale", .75F, 1.25F, 1.0F),
        FONT_SCALE("Розмір шрифту", "Размер шрифта", "Font size", .85F, 1.20F, 1.0F),
        ANIMATION("Швидкість анімації", "Скорость анимации", "Animation speed", .45F, 1.8F, 1.0F),
        GLOW("Інтенсивність світла", "Интенсивность света", "Glow intensity", 0.0F, 1.0F, .36F),
        SPACING("Відступи HUD", "Отступы HUD", "HUD spacing", 0.0F, 12.0F, 3.0F),
        REFRACTION("Заломлення краю", "Преломление края", "Edge refraction", 0.0F, 1.0F, .24F),
        CHROMATIC("Кольоровий контур", "Цветовой контур", "Chromatic edge", 0.0F, 1.0F, .12F);

        private final String ukrainian, russian, english;
        private final float min, max, initial;

        Metric(String ukrainian, String russian, String english, float min, float max, float initial) {
            this.ukrainian = ukrainian;
            this.russian = russian;
            this.english = english;
            this.min = min;
            this.max = max;
            this.initial = initial;
        }

        String label() { return DashLanguage.text(ukrainian, russian, english); }

        String display() {
            float value = value();
            return switch (this) {
                case RADIUS, SPACING -> Math.round(value) + " px";
                default -> Math.round(value * 100.0F) + "%";
            };
        }

        float value() { return metrics[ordinal()]; }
        float position() { return (value() - min) / (max - min); }

        void setPosition(float position) {
            float value = Mth.lerp(Mth.clamp(position, 0.0F, 1.0F), min, max);
            if (this == RADIUS || this == SPACING) value = Math.round(value);
            if (Float.isFinite(value) && value != value()) {
                metrics[ordinal()] = value;
                dirty = true;
            }
        }
    }

    static boolean hasCustomAccent() { return accentOverride != 0; }
    static int accentTarget() { return accentOverride == 0 ? HudSettings.presetAccent() : accentOverride; }
    static int background() { return backgroundOverride == 0 ? HudSettings.presetBackground() : backgroundOverride; }
    static String menuThemeName() { return HudSettings.isObsidian() ? "Eclipse" : HudSettings.themeName(); }
    static int menuAccentTarget() {
        return !hasCustomAccent() && HudSettings.isObsidian() ? MENU_ACCENT : accentTarget();
    }
    static int menuAccent() {
        int requested = menuAccentTarget();
        if (toMenuAccent == 0) fromMenuAccent = toMenuAccent = requested;
        long now = System.nanoTime();
        float progress = Mth.clamp((now - menuAccentChangedAt) * animationScale() / 200_000_000F, 0.0F, 1.0F);
        int blended = progress >= 1.0F ? toMenuAccent
                : ARGB.srgbLerp(progress * (2.0F - progress), fromMenuAccent, toMenuAccent);
        if (requested != toMenuAccent) {
            fromMenuAccent = blended;
            toMenuAccent = requested;
            menuAccentChangedAt = now;
        }
        return blended;
    }
    static int menuBackground() {
        if (backgroundOverride != 0) return backgroundOverride;
        return HudSettings.isObsidian() ? MENU_BASE : ARGB.srgbLerp(.42F, MENU_BASE, HudSettings.presetBackground());
    }
    static float panelOpacity() { return Metric.OPACITY.value(); }
    static int cornerRadius() { return Math.round(Metric.RADIUS.value()); }
    static float uiScale() { return Metric.UI_SCALE.value(); }
    static float fontScale() { return Metric.FONT_SCALE.value(); }
    static float animationScale() { return Metric.ANIMATION.value(); }
    static int hudSpacing() { return Math.round(Metric.SPACING.value()); }
    static boolean blur() { return HudSettings.blur(); }
    static boolean glass() { return glass; }

    static int colorFirst() { return menuAccentTarget(); }
    static int colorSecond() { return gradientSecond; }
    static ColorPreset colorPreset() { return selectedColorPreset; }
    static GradientDirection direction() { return gradientDirection; }
    static boolean gradientEnabled() { return gradientEnabled; }
    static float themeIntensity() { return themeIntensity; }
    static float gradientIntensity() { return gradientIntensity; }

    static void setColorFirst(int value) {
        setAccent(value);
        selectedColorPreset = ColorPreset.CUSTOM;
    }
    static void setColorSecond(int value) {
        gradientSecond = value | 0xFF000000;
        dirty = true;
    }
    static void selectColorPreset(ColorPreset preset) {
        if (preset == null) return;
        if (preset != ColorPreset.CUSTOM) setAccent(preset.color);
        selectedColorPreset = preset;
        setGradientEnabled(false);
        dirty = true;
    }
    static void selectGradientPreset(GradientPreset preset) {
        if (preset == null) return;
        setAccent(preset.first);
        gradientSecond = preset.second;
        selectedColorPreset = ColorPreset.CUSTOM;
        setGradientEnabled(true);
        dirty = true;
    }
    static void setDirection(GradientDirection value) {
        if (value != null && value != gradientDirection) {
            previousDirection = gradientDirection; gradientDirection = value;
            directionChangedAt = System.nanoTime(); styleInitialized = true; dirty = true;
        }
    }
    static void setGradientEnabled(boolean value) {
        if (gradientEnabled != value) {
            long now = System.nanoTime();
            fromGradientMix = currentGradientMix(now); toGradientMix = value ? 1F : 0F;
            gradientMixChangedAt = now; gradientEnabled = value; styleInitialized = true; dirty = true;
        }
    }
    static void setThemeIntensity(float value) {
        if (Float.isFinite(value)) { themeIntensity = Mth.clamp(value, 0F, .30F); dirty = true; }
    }
    static void setGradientIntensity(float value) {
        if (Float.isFinite(value)) { gradientIntensity = Mth.clamp(value, 0F, 1F); dirty = true; }
    }
    static void swapGradient() {
        int first = colorFirst();
        setColorFirst(gradientSecond);
        setColorSecond(first);
    }
    static float themeAmountAt(float x, float y) { return themeIntensity; }
    static int tintAt(float x, float y) {
        styleInitialized = true;
        int first = menuAccent();
        int second = smoothGradientSecond();
        x = Mth.clamp(x, 0F, 1F); y = Mth.clamp(y, 0F, 1F);
        long now = System.nanoTime();
        float phase = easing(now, directionChangedAt);
        float position = Mth.lerp(phase, gradientPosition(previousDirection, x, y), gradientPosition(gradientDirection, x, y));
        return ARGB.srgbLerp(position * gradientIntensity * currentGradientMix(now), first, second);
    }
    private static float gradientPosition(GradientDirection direction, float x, float y) {
        return switch (direction) {
            case HORIZONTAL -> x;
            case VERTICAL -> y;
            case DIAGONAL -> (x + y) * .5F;
            case RADIAL -> Math.min(1F, (float) Math.hypot(x - .5F, y - .5F) * 1.41421356F);
        };
    }
    private static float currentGradientMix(long now) {
        return Mth.lerp(easing(now, gradientMixChangedAt), fromGradientMix, toGradientMix);
    }
    private static float easing(long now, long start) {
        float t = Mth.clamp((now - start) * animationScale() / 200_000_000F, 0F, 1F);
        return t * (2F - t);
    }
    private static int smoothGradientSecond() {
        int requested = gradientSecond;
        if (toGradientSecond == 0) fromGradientSecond = toGradientSecond = requested;
        long now = System.nanoTime();
        float progress = Mth.clamp((now - gradientSecondChangedAt) * animationScale() / 200_000_000F, 0F, 1F);
        int blended = progress >= 1F ? toGradientSecond : ARGB.srgbLerp(progress * (2F - progress), fromGradientSecond, toGradientSecond);
        if (requested != toGradientSecond) {
            fromGradientSecond = blended; toGradientSecond = requested; gradientSecondChangedAt = now;
        }
        return blended;
    }

    static int accent() {
        int requested = accentTarget();
        if (toAccent == 0) {
            fromAccent = requested;
            toAccent = requested;
        }
        if (fromAccent == toAccent && requested == toAccent) return toAccent;
        long now = System.nanoTime();
        int blended = blendAccent(now);
        if (requested != toAccent) {
            fromAccent = blended;
            toAccent = requested;
            accentChangedAt = now;
        }
        return blended;
    }

    private static int blendAccent(long now) {
        float progress = Mth.clamp((now - accentChangedAt) * animationScale() / 200_000_000F, 0.0F, 1.0F);
        if (progress == 1.0F) {
            fromAccent = toAccent;
            return toAccent;
        }
        return ARGB.srgbLerp(progress * (2.0F - progress), fromAccent, toAccent);
    }

    static int panel(int fallback) {
        int surface = backgroundOverride == 0 ? fallback : ARGB.srgbLerp(.72F, fallback | 0xFF000000, backgroundOverride);
        return alpha(surface, Math.round((fallback >>> 24) * panelOpacity()));
    }

    static void drawPanel(GuiGraphics graphics, int x, int y, int right, int bottom, int base, boolean active) {
        int radius = Math.min(cornerRadius(), Math.min(right - x, bottom - y) / 2);
        int edge = active ? ARGB.srgbLerp(.45F, MENU_BORDER, menuAccent()) : MENU_BORDER;
        DashShape.frame(graphics, x, y, right, bottom, radius,
                alpha(edge, Math.round((base >>> 24) * .72F)), panel(base));
    }

    static void setAccent(int argb) {
        accentOverride = argb | 0xFF000000;
        selectedColorPreset = presetForColor(accentOverride);
        dirty = true;
    }

    static void setBackground(int argb) {
        backgroundOverride = argb | 0xFF000000;
        dirty = true;
    }

    static void setGlass(boolean enabled) {
        glass = enabled;
        dirty = true;
    }

    static void cyclePreset() {
        accentOverride = 0;
        backgroundOverride = 0;
        HudSettings.cycleTheme(1);
        selectedColorPreset = presetForColor(menuAccentTarget());
        HudSettings.save();
        dirty = true;
        save();
    }

    static boolean selectPreset(String preset) {
        accentOverride = 0;
        backgroundOverride = 0;
        HudSettings.applyAppearance(preset.toUpperCase(Locale.ROOT), HudSettings.blur());
        selectedColorPreset = presetForColor(menuAccentTarget());
        HudSettings.save();
        dirty = true;
        return save();
    }

    static void reset() {
        System.arraycopy(defaultMetrics(), 0, metrics, 0, metrics.length);
        accentOverride = 0;
        backgroundOverride = 0;
        glass = true;
        gradientSecond = 0xFF7855D9;
        selectedColorPreset = ColorPreset.BLUE;
        gradientDirection = GradientDirection.HORIZONTAL;
        gradientEnabled = false;
        fromGradientMix = toGradientMix = 0F;
        previousDirection = gradientDirection;
        themeIntensity = .18F;
        gradientIntensity = 1F;
        HudSettings.applyAppearance(HudSettings.themeId(), false);
        HudSettings.save();
        dirty = true;
    }

    static boolean isFavorite(String id) { return favorites.contains(id); }

    static boolean toggleFavorite(String id) {
        if (favorites.remove(id)) {
            dirty = true;
            save();
            return false;
        }
        if (!validFavorite(id) || favorites.size() >= MAX_FAVORITES) return false;
        favorites.add(id);
        dirty = true;
        save();
        return true;
    }

    static List<String> themeNames() { return List.copyOf(themes.keySet()); }

    static boolean saveTheme(String candidate) {
        String name = candidate.strip();
        if (!THEME_NAME.matcher(name).matches() || !themes.containsKey(name) && themes.size() >= MAX_THEMES) {
            return false;
        }
        Theme old = themes.put(name, snapshot());
        dirty = true;
        if (save()) return true;
        if (old == null) themes.remove(name);
        else themes.put(name, old);
        return false;
    }

    static boolean loadTheme(String name) {
        Theme theme = themes.get(name);
        if (theme == null) return false;
        apply(theme, true);
        return save();
    }

    static boolean deleteTheme(String name) {
        Theme old = themes.remove(name);
        if (old == null) return false;
        dirty = true;
        if (save()) return true;
        themes.put(name, old);
        return false;
    }

    static String hex(int color) {
        return String.format(Locale.ROOT, "%06X", color & 0xFFFFFF);
    }

    static int parseHex(String color) {
        String value = color.strip();
        if (value.startsWith("#")) value = value.substring(1);
        if (value.length() != 6) throw new IllegalArgumentException("Expected six hexadecimal digits");
        for (int i = 0; i < value.length(); i++) {
            if (Character.digit(value.charAt(i), 16) < 0) throw new IllegalArgumentException("Invalid color");
        }
        return Integer.parseInt(value, 16) | 0xFF000000;
    }

    static void load() {
        Path path = file();
        try {
            if (!Files.isRegularFile(path) || Files.size(path) > MAX_FILE_BYTES) return;
            try (var input = Files.newBufferedReader(path)) {
                Store stored = GSON.fromJson(input, Store.class);
                if (stored == null) return;
                if (stored.current() != null) apply(stored.current(), false);
                themes.clear();
                if (stored.themes() != null) {
                    for (var entry : stored.themes().entrySet()) {
                        if (themes.size() >= MAX_THEMES) break;
                        if (THEME_NAME.matcher(entry.getKey()).matches() && entry.getValue() != null) {
                            themes.put(entry.getKey(), entry.getValue());
                        }
                    }
                }
                favorites.clear();
                if (stored.favorites() != null) {
                    for (String id : stored.favorites()) {
                        if (favorites.size() >= MAX_FAVORITES) break;
                        if (validFavorite(id)) favorites.add(id);
                    }
                }
                dirty = false;
            }
        } catch (IOException | JsonParseException | IllegalArgumentException problem) {
            LOGGER.warn("Could not read Dash appearance", problem);
        }
    }

    static boolean save() {
        if (!dirty) return true;
        try {
            Path target = DashConfigSession.fileForSave(FILE_NAME);
            if (target == null) return false;
            writeJson(target, GSON.toJson(new Store(snapshot(), themes, favorites)));
            dirty = false;
            return true;
        } catch (IOException problem) {
            LOGGER.warn("Could not save Dash appearance", problem);
            return false;
        }
    }

    static void writeProfile(Properties properties) {
        properties.setProperty(PROFILE_KEY, GSON.toJson(snapshot()));
    }

    static void applyProfile(Properties properties) {
        String stored = properties.getProperty(PROFILE_KEY);
        if (stored == null || stored.length() > 8192) return;
        try {
            Theme selected = GSON.fromJson(stored, Theme.class);
            if (selected != null) {
                apply(selected, true);
                save();
            }
        } catch (JsonParseException | IllegalArgumentException problem) {
            LOGGER.warn("Ignoring invalid Dash appearance in profile", problem);
        }
    }

    private static boolean validFavorite(String id) { return id != null && !id.isBlank() && id.length() <= 160; }
    private static final String FILE_NAME = "dash-appearance.json";
    private static void writeJson(Path target, String json) throws IOException {
        DashConfigSession.checkWrite();
        Path temporary = Files.createTempFile(target.getParent(), "visuals-theme-", ".tmp");
        try {
            Files.writeString(temporary, json);
            DashConfigSession.checkWrite();
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            DashConfigSession.discardTemporary(temporary);
        }
    }

    private static Path file() { return DashConfigSession.root().resolve(FILE_NAME); }
    private static int alpha(int rgb, int alpha) { return (alpha << 24) | (rgb & 0xFFFFFF); }

    private static float[] defaultMetrics() {
        float[] values = new float[METRICS.length];
        for (Metric metric : METRICS) values[metric.ordinal()] = metric.initial;
        return values;
    }

    private static Theme snapshot() {
        return new Theme(HudSettings.themeId(), blur(), glass, accentOverride, backgroundOverride, metrics.clone(),
                new ThemeStyle(gradientSecond, selectedColorPreset, gradientDirection, gradientEnabled, themeIntensity, gradientIntensity));
    }

    private static void apply(Theme theme, boolean updateLegacy) {
        long transitionTime = System.nanoTime();
        float priorGradientMix = currentGradientMix(transitionTime);
        GradientDirection priorDirection = gradientDirection;
        for (Metric metric : METRICS) {
            int index = metric.ordinal();
            float[] stored = theme.metrics();
            float value = stored != null && index < stored.length ? stored[index] : metric.initial;
            metrics[index] = Float.isFinite(value) ? Mth.clamp(value, metric.min, metric.max) : metric.initial;
        }
        accentOverride = theme.accent() == 0 ? 0 : theme.accent() | 0xFF000000;
        backgroundOverride = theme.background() == 0 ? 0 : theme.background() | 0xFF000000;
        glass = theme.glass();
        ThemeStyle style = theme.style();
        if (style == null) {
            gradientSecond = 0xFF7855D9;
            selectedColorPreset = accentOverride == 0 ? ColorPreset.BLUE : presetForColor(accentOverride);
            gradientDirection = GradientDirection.HORIZONTAL;
            gradientEnabled = false;
            themeIntensity = .18F;
            gradientIntensity = 1F;
        } else {
            gradientSecond = style.second() == 0 ? 0xFF7855D9 : style.second() | 0xFF000000;
            selectedColorPreset = style.colorPreset() == null ? presetForColor(colorFirst()) : style.colorPreset();
            gradientDirection = style.direction() == null ? GradientDirection.HORIZONTAL : style.direction();
            gradientEnabled = style.gradientEnabled();
            themeIntensity = bounded(style.themeIntensity(), .18F, .30F);
            gradientIntensity = bounded(style.gradientIntensity(), 1F, 1F);
        }
        if (updateLegacy) {
            HudSettings.applyAppearance(theme.preset(), theme.blur());
            HudSettings.save();
        }
        if (style == null) selectedColorPreset = presetForColor(menuAccentTarget());
        if (styleInitialized) {
            fromGradientMix = priorGradientMix;
            toGradientMix = gradientEnabled ? 1F : 0F;
            gradientMixChangedAt = transitionTime;
            previousDirection = priorDirection;
            directionChangedAt = transitionTime;
        } else {
            fromGradientMix = toGradientMix = gradientEnabled ? 1F : 0F;
            previousDirection = gradientDirection;
            styleInitialized = true;
        }
        dirty = true;
    }

    private static ColorPreset presetForColor(int color) {
        for (ColorPreset preset : ColorPreset.values()) if (preset != ColorPreset.CUSTOM && preset.color == color) return preset;
        return ColorPreset.CUSTOM;
    }
    private static float bounded(Float value, float fallback, float maximum) {
        return value == null || !Float.isFinite(value) ? fallback : Mth.clamp(value, 0F, maximum);
    }
    private record ThemeStyle(int second, ColorPreset colorPreset, GradientDirection direction,
                              boolean gradientEnabled, Float themeIntensity, Float gradientIntensity) {}
    private record Theme(String preset, boolean blur, boolean glass, int accent, int background, float[] metrics, ThemeStyle style) {}
    private record Store(Theme current, Map<String, Theme> themes, Set<String> favorites) {}
}
