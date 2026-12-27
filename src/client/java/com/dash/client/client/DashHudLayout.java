package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import org.slf4j.Logger;

public final class DashHudLayout {
    static final float MIN_SIZE = .65F;
    static final float MAX_SIZE = 1.75F;
    static final float MIN_OPACITY = .25F;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String KEY = "hudLayout.";
    private static final int MARGIN = 5;
    private static final Widget[] WIDGETS = Widget.values();
    private static final Entry[] ENTRIES = new Entry[WIDGETS.length];
    private static final RuntimeBounds[] BOUNDS = new RuntimeBounds[WIDGETS.length];
    private static boolean dirty;
    private static float widgetOpacity = 1;
    private static int widgetAccent;

    static {
        for (Widget widget : WIDGETS) {
            ENTRIES[widget.ordinal()] = new Entry();
            BOUNDS[widget.ordinal()] = new RuntimeBounds();
        }
    }

    enum Widget {
        WATERMARK("Водяний знак", "Водяной знак", "Watermark", 200, 25, .50F, .00F),
        FPS("FPS", "FPS", "FPS", 104, 13, .00F, .08F),
        KEYSTROKES("Клавіші руху", "Клавиши движения", "Keystrokes", 104, 13, .00F, .14F),
        ARMOR("Броня", "Броня", "Armor", 104, 40, .00F, .26F),
        POTIONS("Ефекти зілля", "Эффекты зелий", "Potions", 104, 28, .00F, .48F),
        TARGET("Панель цілі", "Панель цели", "Target HUD", 150, 34, .55F, .63F),
        TOTEMS("Тотеми", "Тотемы", "Totems", 104, 13, .00F, .58F),
        HIT_FEEDBACK("Останній удар", "Последний удар", "Hit feedback", 104, 30, .00F, .68F),
        HELPER("FT Helper", "FT Helper", "FT Helper", 180, 55, .00F, .76F);

        final String uk;
        final String ru;
        final String en;
        final int width;
        final int height;
        final float x;
        final float y;
        final String prefix;

        Widget(String uk, String ru, String en, int width, int height, float x, float y) {
            this.uk = uk;
            this.ru = ru;
            this.en = en;
            this.width = width;
            this.height = height;
            this.x = x;
            this.y = y;
            prefix = KEY + name().toLowerCase(Locale.ROOT) + ".";
        }

        String label() { return text(uk, ru, en); }

    }

    private static final class Entry {
        private float x = Float.NaN;
        private float y = Float.NaN;
        private float size = 1;
        private float opacity = 1;
        private int accent;
        private int visibility = -1;
    }

    private static final class RuntimeBounds {
        private int width;
        private int height;
        private float scale;
        private float x = Float.NaN;
        private float y = Float.NaN;
    }

    private DashHudLayout() {}

    static boolean enabled(Widget widget) {
        return DashClientClient.hudWidgetFeatureEnabled(widget);
    }

    static void toggle(Widget widget) {
        boolean value = !enabled(widget);
        entry(widget).visibility = value ? 1 : 0;
        DashClientClient.setHudWidgetEnabled(widget, value);
        dirty = true;
        save();
    }

    static float size(Widget widget) { return entry(widget).size; }
    static float opacity(Widget widget) { return entry(widget).opacity; }

    static int accent(Widget widget) { return entry(widget).accent; }
    static int accentOr(int defaultColor) { return widgetAccent == 0 ? defaultColor : widgetAccent; }
    static float opacityMultiplier() { return widgetOpacity; }

    static void size(Widget widget, float value) {
        entry(widget).size = Mth.clamp(value, MIN_SIZE, MAX_SIZE);
        dirty = true;
    }

    static void opacity(Widget widget, float value) {
        entry(widget).opacity = Mth.clamp(value, MIN_OPACITY, 1);
        dirty = true;
    }

    static void accent(Widget widget, int value) {
        entry(widget).accent = value == 0 ? 0 : value | 0xFF000000;
        dirty = true;
    }

    static void reset(Widget widget) {
        var entry = entry(widget);
        entry.x = Float.NaN;
        entry.y = Float.NaN;
        entry.size = 1;
        entry.opacity = 1;
        entry.accent = 0;
        dirty = true;
        save();
    }

    static void resetPositions() {
        for (var entry : ENTRIES) {
            entry.x = Float.NaN;
            entry.y = Float.NaN;
        }
        dirty = true;
        save();
    }

    static void move(Widget widget, float x, float y, int width, int height) {
        if (widget == Widget.WATERMARK) return;
        var entry = entry(widget);
        entry.x = normalize(x - MARGIN, width - displayedWidth(widget, width, height) - 2 * MARGIN);
        entry.y = normalize(y - MARGIN, height - displayedHeight(widget, width, height) - 2 * MARGIN);
        dirty = true;
    }

    static boolean begin(GuiGraphics graphics, Widget widget, int x, int y, int w, int h) {
        return begin(graphics, widget, x, y, w, h, 1);
    }

    static boolean begin(GuiGraphics graphics, Widget widget, int x, int y, int w, int h, float baseScale) {
        return place(graphics, widget, x * baseScale, y * baseScale, w, h, baseScale, baseScale, x, y);
    }

    static boolean beginProjected(GuiGraphics graphics, Widget widget, float x, float y, int w, int h, float baseScale) {
        return place(graphics, widget, x, y, w, h, baseScale, 1, 0, 0);
    }

    static void beginWatermark(GuiGraphics graphics, int width, int height, float scale) {
        RuntimeBounds bounds = bounds(Widget.WATERMARK);
        bounds.width = width;
        bounds.height = height;
        bounds.scale = scale;
        float displayed = displayedScale(entry(Widget.WATERMARK), bounds, graphics.guiWidth(), graphics.guiHeight());
        graphics.pose().pushMatrix();
        graphics.pose().translate(positionX(Widget.WATERMARK, graphics.guiWidth(), graphics.guiHeight()),
                positionY(Widget.WATERMARK, graphics.guiWidth(), graphics.guiHeight())).scale(displayed);
        widgetOpacity = entry(Widget.WATERMARK).opacity;
        widgetAccent = entry(Widget.WATERMARK).accent;
    }

    private static boolean place(GuiGraphics graphics, Widget widget, float fallbackX, float fallbackY,
                                 int w, int h, float baseScale, float parentScale, int sourceX, int sourceY) {
        if (!enabled(widget) || baseScale <= 0 || parentScale <= 0) return false;
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        var entry = entry(widget);
        var bounds = bounds(widget);
        bounds.width = w;
        bounds.height = h;
        bounds.scale = baseScale;
        bounds.x = fallbackX;
        bounds.y = fallbackY;
        float scale = displayedScale(entry, bounds, width, height);
        int guiScale = (int) Minecraft.getInstance().getWindow().getGuiScale();
        float x = DashTypography.snap(positionX(widget, width, height), guiScale);
        float y = DashTypography.snap(positionY(widget, width, height), guiScale);
        graphics.pose().pushMatrix();
        graphics.pose().translate(x / parentScale, y / parentScale).scale(scale / parentScale).translate(-sourceX, -sourceY);
        widgetOpacity = entry.opacity;
        widgetAccent = entry.accent;
        return true;
    }

    static void end(GuiGraphics graphics) {
        graphics.pose().popMatrix();
        widgetOpacity = 1;
        widgetAccent = 0;
    }

    static float displayedWidth(Widget widget, int width, int height) {
        var bounds = bounds(widget);
        return (bounds.width == 0 ? widget.width : bounds.width) * displayedScale(entry(widget), bounds, width, height);
    }

    static float displayedHeight(Widget widget, int width, int height) {
        var bounds = bounds(widget);
        return (bounds.height == 0 ? widget.height : bounds.height) * displayedScale(entry(widget), bounds, width, height);
    }

    static float positionX(Widget widget, int width, int height) {
        if (widget == Widget.WATERMARK) return (width - displayedWidth(widget, width, height)) * .5F;
        float span = Math.max(0, width - 2 * MARGIN - displayedWidth(widget, width, height));
        float custom = entry(widget).x;
        float fallback = bounds(widget).x;
        if (Float.isFinite(custom)) return MARGIN + custom * span;
        if (Float.isFinite(fallback)) return Mth.clamp(fallback, MARGIN, MARGIN + span);
        return MARGIN + widget.x * span;
    }

    static float positionY(Widget widget, int width, int height) {
        if (widget == Widget.WATERMARK) {
            return (float) (35.0 / Math.max(1.0, Minecraft.getInstance().getWindow().getGuiScale()));
        }
        float span = Math.max(0, height - 2 * MARGIN - displayedHeight(widget, width, height));
        float custom = entry(widget).y;
        float fallback = bounds(widget).y;
        if (Float.isFinite(custom)) return MARGIN + custom * span;
        if (Float.isFinite(fallback)) return Mth.clamp(fallback, MARGIN, MARGIN + span);
        return MARGIN + widget.y * span;
    }

    private static float displayedScale(Entry entry, RuntimeBounds bounds, int width, int height) {
        float base = bounds.scale > 0 ? bounds.scale : HudSettings.scale();
        float maxX = (width - 2F * MARGIN) / Math.max(1, bounds.width);
        float maxY = (height - 2F * MARGIN) / Math.max(1, bounds.height);
        return Math.min(base * entry.size, Math.max(.05F, Math.min(maxX, maxY)));
    }

    private static float normalize(float position, float span) {
        return span > 0 ? Mth.clamp(position / span, 0, 1) : 0;
    }

    private static Entry entry(Widget widget) { return ENTRIES[widget.ordinal()]; }
    private static RuntimeBounds bounds(Widget widget) { return BOUNDS[widget.ordinal()]; }
    private static final String FILE_NAME = "dash-hud-layout.properties";
    private static Path file() { return VisualBindings.configFile(FILE_NAME); }

    static void load() {
        try {
            read(VisualBindings.load(file()));
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read the Dash HUD layout", exception);
        }
    }

    static void save() {
        if (!dirty) return;
        var properties = new Properties();
        capture(properties);
        try {
            Path target = DashConfigSession.fileForSave(FILE_NAME);
            if (target == null) return;
            VisualBindings.save(target, properties, "Dash HUD layout");
            dirty = false;
        } catch (IOException exception) {
            LOGGER.warn("Could not save the Dash HUD layout", exception);
        }
    }

    static void capture(Properties properties) {
        properties.setProperty(KEY + "version", "1");
        for (Widget widget : WIDGETS) {
            var entry = entry(widget);
            if (Float.isFinite(entry.x)) properties.setProperty(widget.prefix + "x", Float.toString(entry.x));
            if (Float.isFinite(entry.y)) properties.setProperty(widget.prefix + "y", Float.toString(entry.y));
            properties.setProperty(widget.prefix + "size", Float.toString(entry.size));
            properties.setProperty(widget.prefix + "opacity", Float.toString(entry.opacity));
            properties.setProperty(widget.prefix + "accent", Integer.toUnsignedString(entry.accent));
            properties.setProperty(widget.prefix + "visible", Boolean.toString(enabled(widget)));
        }
    }

    static void apply(Properties properties) {
        if (read(properties)) {
            dirty = true;
            save();
        }
    }

    private static boolean read(Properties properties) {
        if (!"1".equals(properties.getProperty(KEY + "version"))) return false;
        for (Widget widget : WIDGETS) {
            var entry = entry(widget);
            entry.x = readFloat(properties, widget.prefix + "x", Float.NaN, 0, 1);
            entry.y = readFloat(properties, widget.prefix + "y", Float.NaN, 0, 1);
            entry.size = readFloat(properties, widget.prefix + "size", 1, MIN_SIZE, MAX_SIZE);
            entry.opacity = readFloat(properties, widget.prefix + "opacity", 1, MIN_OPACITY, 1);
            entry.accent = readColor(properties.getProperty(widget.prefix + "accent", "0"));
            entry.visibility = switch (properties.getProperty(widget.prefix + "visible", "")) {
                case "true" -> 1;
                case "false" -> 0;
                default -> -1;
            };
            if (entry.visibility >= 0) DashClientClient.setHudWidgetEnabled(widget, entry.visibility == 1);
        }
        return true;
    }

    private static float readFloat(Properties properties, String key, float fallback, float min, float max) {
        String text = properties.getProperty(key);
        if (text == null) return fallback;
        try {
            float value = Float.parseFloat(text);
            return Float.isFinite(value) ? Mth.clamp(value, min, max) : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int readColor(String text) {
        try {
            int value = Integer.parseUnsignedInt(text);
            return value == 0 ? 0 : value | 0xFF000000;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

}
