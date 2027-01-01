package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashDashboardScreen.Icon;
import net.minecraft.client.gui.Font;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.slf4j.Logger;

public final class DashHudLayout {
    static final float MIN_SIZE = .65F;
    static final float MAX_SIZE = 1.75F;
    static final float MIN_OPACITY = .25F;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String KEY = "hudLayout.";
    private static final int MARGIN = 5;
    private static final int METRIC_WIDTH = 104;
    private static final int METRIC_HEIGHT = 13;
    private static final long CLICK_WINDOW = 1_000_000_000L;
    private static final long NOTICE_DURATION = 3_500_000_000L;
    private static final Widget[] WIDGETS = Widget.values();
    private static final Entry[] ENTRIES = new Entry[WIDGETS.length];
    private static final RuntimeBounds[] BOUNDS = new RuntimeBounds[WIDGETS.length];
    private static final long[] CLICKS = new long[128];
    private static final Notice[] NOTICES = new Notice[4];
    private static final String[] ACTIVE_NAMES = new String[8];
    private static final Icon[] ACTIVE_ICONS = new Icon[8];
    private static List<DashClientClient.DashboardModule> moduleList = List.of();
    private static boolean[] moduleStates = {};
    private static int clickHead;
    private static int clickCount;
    private static int sampledClicks = -1;
    private static int activeCount;
    private static int visibleActiveCount;
    private static int noticeCount;
    private static int lastX;
    private static int lastY;
    private static int lastZ;
    private static String coordinates = "";
    private static String rate = "0";
    private static String activeOverflow = "";
    private static String waypoint;
    private static Object world;
    private static boolean worldReady;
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
        WATERMARK("Водяний знак", "Водяной знак", "Watermark", 250, 18, .50F, .10F),
        FPS("FPS", "FPS", "FPS", 104, 13, .00F, .08F),
        PING("Пінг", "Пинг", "Ping", 104, 13, 1.00F, .00F),
        COORDINATES("Координати", "Координаты", "Coordinates", 166, 13, .00F, .91F),
        CPS("Кліки/с", "Клики/с", "CPS", 104, 13, .00F, .97F),
        KEYSTROKES("Клавіші руху", "Клавиши движения", "Keystrokes", 104, 13, .00F, .14F),
        ARMOR("Броня", "Броня", "Armor", 92, 34, .50F, .99F),
        POTIONS("Ефекти зілля", "Эффекты зелий", "Potions", 112, 67, .00F, .41F),
        NOTIFICATIONS("Повідомлення", "Уведомления", "Notifications", 180, 20, .50F, .70F),
        TARGET("Панель цілі", "Панель цели", "Target HUD", DashHud.TARGET_WIDTH, DashHud.TARGET_HEIGHT, .64F, .432F),
        ACTIVE_MODULES("Активні модулі", "Активные модули", "Active modules", 104, 45, 1.00F, .45F),
        WAYPOINTS("Мітки маршруту", "Точки маршрута", "Waypoints", 104, 13, .00F, .85F),
        STAFF("Модератори", "Модераторы", "StaffList", 104, 24, 1.00F, .36F),
        KEYBINDS("Гарячі клавіші", "Горячие клавиши", "Keybinds", 112, 81, .16F, .23F),
        RADAR("Радар", "Радар", "Radar", 104, 31, 1.00F, .14F),
        SERVER_TPS("TPS сервера", "TPS сервера", "Server TPS", 104, 13, 1.00F, .07F),
        COOLDOWNS("Перезарядка", "Перезарядки", "Cooldowns", 112, 67, .32F, .23F),
        TOTEMS("Тотеми", "Тотемы", "Totems", 104, 13, .00F, .58F),
        HIT_FEEDBACK("Останній удар", "Последний удар", "Hit feedback", 104, 30, .00F, .68F),
        INVENTORY("Інвентар", "Инвентарь", "Inventory", 166, 58, .50F, .80F),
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

        boolean usesLegacyFeature() {
            return switch (this) {
                case ACTIVE_MODULES, CPS, COORDINATES, NOTIFICATIONS, INVENTORY -> false;
                default -> true;
            };
        }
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

    private record Notice(String title, String detail, long started, Icon icon) {}

    private DashHudLayout() {}

    static boolean enabled(Widget widget) {
        if (widget.usesLegacyFeature()) return DashClientClient.hudWidgetFeatureEnabled(widget);
        int visibility = entry(widget).visibility;
        if (visibility >= 0) return visibility == 1;
        return switch (widget) {
            case COORDINATES, CPS, NOTIFICATIONS, INVENTORY -> true;
            default -> false;
        };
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
        entry.y = normalize(y - MARGIN, verticalAnchorSpan(widget, width, height));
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

    static boolean beginTarget(GuiGraphics graphics) {
        var target = Widget.TARGET;
        return place(graphics, target, Float.NaN, Float.NaN, target.width, target.height, HudSettings.scale(), 1, 0, 0);
    }

    static void beginWatermark(GuiGraphics graphics, int width, int height, float scale) {
        RuntimeBounds bounds = bounds(Widget.WATERMARK);
        bounds.width = width;
        bounds.height = height;
        bounds.scale = scale;
        float displayed = displayedScale(Widget.WATERMARK, graphics.guiWidth(), graphics.guiHeight());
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
        float scale = displayedScale(widget, width, height);
        int guiScale = Minecraft.getInstance().getWindow().getGuiScale();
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
        return (bounds.width == 0 ? widget.width : bounds.width) * displayedScale(widget, width, height);
    }

    static float displayedHeight(Widget widget, int width, int height) {
        var bounds = bounds(widget);
        return (bounds.height == 0 ? widget.height : bounds.height) * displayedScale(widget, width, height);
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
            return Math.min(height*.105F, Math.max(MARGIN, height - MARGIN - displayedHeight(widget,width,height)));
        }
        float span = Math.max(0, height - 2 * MARGIN - displayedHeight(widget, width, height));
        float custom = entry(widget).y;
        float fallback = bounds(widget).y;
        if (Float.isFinite(custom)) {
            float reference = widget == Widget.TARGET ? verticalAnchorSpan(widget, width, height) : span;
            return MARGIN + Math.min(span, custom * reference);
        }
        if (Float.isFinite(fallback)) return Mth.clamp(fallback, MARGIN, MARGIN + span);
        return MARGIN + widget.y * span;
    }

    private static float verticalAnchorSpan(Widget widget, int width, int height) {
        // Existing hudLayout.target.y values use a 34-unit reference card. Keep that reference
        // for both drag and restore. The visible card is clamped at the bottom edge.
        float referenceHeight = widget == Widget.TARGET
                ? 34 * displayedScale(widget, width, height) : displayedHeight(widget, width, height);
        return Math.max(0, height - 2 * MARGIN - referenceHeight);
    }

    private static float displayedScale(Widget widget, int width, int height) {
        var bounds = bounds(widget);
        float base = widget == Widget.HELPER && bounds.scale > 0 ? bounds.scale : DashHud.scale(width,height);
        if (widget == Widget.WATERMARK) base = DashHud.stripScale(width,height);
        if (widget == Widget.KEYBINDS || widget == Widget.POTIONS || widget == Widget.COOLDOWNS)
            base = DashHud.panelScale(width,height);
        int w = bounds.width == 0 ? widget.width : bounds.width;
        int h = bounds.height == 0 ? widget.height : bounds.height;
        if (widget == Widget.TARGET) {
            // Identical in the editor and in game, even before the first target appears.
            w = widget.width;
            h = widget.height;
            base = Math.min(DashHud.scale(width,height), width * .44F / (w + 28));
        }
        float maxX = (width - 2F * MARGIN) / Math.max(1, w);
        float maxY = (height - 2F * MARGIN) / Math.max(1, h);
        return Math.min(base * entry(widget).size, Math.max(.05F, Math.min(maxX, maxY)));
    }

    private static float normalize(float position, float span) {
        return span > 0 ? Mth.clamp(position / span, 0, 1) : 0;
    }

    private static Entry entry(Widget widget) { return ENTRIES[widget.ordinal()]; }
    private static RuntimeBounds bounds(Widget widget) { return BOUNDS[widget.ordinal()]; }
    private static final String FILE_NAME = "dash-hud-layout.properties";
    private static Path file() { return InventoryBindSupport.configFile(FILE_NAME); }

    static void load() {
        try {
            read(InventoryBindSupport.load(file()));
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
            InventoryBindSupport.save(target, properties, "Dash HUD layout");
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
            if (entry.visibility >= 0) properties.setProperty(widget.prefix + "visible", Boolean.toString(enabled(widget)));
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

    public static void recordLeftClick(Minecraft client) {
        if (client.screen != null && !MirrorSession.localView(client) || client.level == null
                || SaveMode.isPaused() || !enabled(Widget.CPS)) return;
        long now = System.nanoTime();
        expireClicks(now);
        if (clickCount == CLICKS.length) {
            clickHead = (clickHead + 1) % CLICKS.length;
            clickCount--;
        }
        CLICKS[(clickHead + clickCount) % CLICKS.length] = now;
        clickCount++;
    }

    private static void expireClicks(long now) {
        while (clickCount > 0 && now - CLICKS[clickHead] >= CLICK_WINDOW) {
            clickHead = (clickHead + 1) % CLICKS.length;
            clickCount--;
        }
    }

    static void notify(String title, String detail) {
        notify(title,detail,Icon.DASH);
    }

    private static void notify(String title, String detail, Icon icon) {
        if (!enabled(Widget.NOTIFICATIONS) || SaveMode.isPaused()) return;
        if (noticeCount == NOTICES.length) {
            System.arraycopy(NOTICES, 1, NOTICES, 0, --noticeCount);
        }
        NOTICES[noticeCount++] = new Notice(title, detail, System.nanoTime(), icon);
    }

    static void tick(Minecraft client) {
        if (SaveMode.isPaused()) return;
        if (client.level == null || client.player == null) {
            if (worldReady) clearTransient();
            return;
        }
        boolean changedWorld = world != client.level;
        if (changedWorld) {
            DashHud.clear();
            world = client.level;
            clickCount = 0;
            clearNotices();
        }
        DashHud.sample(client);
        long now = System.nanoTime();
        expireClicks(now);
        if (enabled(Widget.CPS) && sampledClicks != clickCount) {
            sampledClicks = clickCount;
            rate = Integer.toString(clickCount);
        }
        if (enabled(Widget.COORDINATES)) {
            var pos = client.player.blockPosition();
            if (coordinates.isEmpty() || lastX != pos.getX() || lastY != pos.getY() || lastZ != pos.getZ()) {
                lastX = pos.getX();
                lastY = pos.getY();
                lastZ = pos.getZ();
                coordinates = lastX + " / " + lastY + " / " + lastZ;
            }
        }
        waypoint = enabled(Widget.WAYPOINTS) ? DashWaypoints.hudSummary(client) : null;
        int expired = 0;
        while (expired < noticeCount && now - NOTICES[expired].started() >= NOTICE_DURATION) expired++;
        if (expired > 0) {
            int oldCount = noticeCount;
            noticeCount -= expired;
            System.arraycopy(NOTICES, expired, NOTICES, 0, noticeCount);
            Arrays.fill(NOTICES, noticeCount, oldCount, null);
        }
        updateModuleStates(changedWorld || !worldReady);
        worldReady = true;
    }

    static void clearTransient() {
        DashHud.clear();
        clickHead = 0;
        clickCount = 0;
        sampledClicks = -1;
        rate = "0";
        Arrays.fill(ACTIVE_NAMES, null);
        activeCount = 0;
        visibleActiveCount = 0;
        activeOverflow = "";
        clearNotices();
        coordinates = "";
        waypoint = null;
        world = null;
        worldReady = false;
    }

    private static void clearNotices() {
        Arrays.fill(NOTICES, 0, noticeCount, null);
        noticeCount = 0;
    }

    private static void updateModuleStates(boolean initial) {
        if (!enabled(Widget.ACTIVE_MODULES) && !enabled(Widget.NOTIFICATIONS)) return;
        if (moduleList.isEmpty()) moduleList = DashClientClient.dashboardModules();
        if (moduleStates.length != moduleList.size()) {
            moduleStates = new boolean[moduleList.size()];
            initial = true;
        }
        int oldOverflow = activeCount - visibleActiveCount;
        activeCount = 0;
        visibleActiveCount = 0;
        for (int i = 0; i < moduleStates.length; i++) {
            var module = moduleList.get(i);
            if (module.category().equals("Client")) continue;
            boolean on = module.enabled().getAsBoolean();
            if (on) {
                activeCount++;
                if (visibleActiveCount < ACTIVE_NAMES.length && enabled(Widget.ACTIVE_MODULES)) {
                    ACTIVE_ICONS[visibleActiveCount] = DashTelemetry.categoryIcon(module.category());
                    ACTIVE_NAMES[visibleActiveCount++] = module.label().get();
                }
            }
            if (!initial && on != moduleStates[i]) {
                notify(module.label().get(), on ? text("Увімкнено", "Включено", "Enabled")
                        : text("Вимкнено", "Выключено", "Disabled"), DashTelemetry.categoryIcon(module.category()));
            }
            moduleStates[i] = on;
        }
        int overflow = activeCount - visibleActiveCount;
        if (overflow != oldOverflow) activeOverflow = overflow > 0 ? "+" + overflow : "";
    }

    static int cps() { return clickCount; }

    static boolean detached(Widget widget) {
        var e = entry(widget);
        return Float.isFinite(e.x) || Float.isFinite(e.y);
    }

    static void drawExtras(GuiGraphics g, Minecraft mc) {
        if (SaveMode.isPaused() || mc.level==null || mc.player==null) return;
        int h=g.guiHeight(), w=g.guiWidth();
        float scale=DashHud.scale(w,h);
        // Vanilla chat ends 40 GUI units above the bottom. Keep the readout below it and clear of the hotbar.
        int y = h - 36;
        int xyzX = 6;
        if (xyzX + Widget.COORDINATES.width * scale * size(Widget.COORDINATES) > w * .5F - 116) {
            xyzX = Math.round((w - Widget.COORDINATES.width * scale * size(Widget.COORDINATES)) * .5F);
            y = Math.round(h * .105F + 45 * scale);
        }
        metric(g, mc, Widget.COORDINATES, xyzX, y, Widget.COORDINATES.width, "XYZ", coordinates);
        if (!DashHud.docked(Widget.CPS)) metric(g, mc, Widget.CPS, 6, h-21, METRIC_WIDTH, "CPS", rate);
        if (waypoint != null) metric(g,mc,Widget.WAYPOINTS,6,h-52,METRIC_WIDTH,
                text("Мітка","Метка","Mark"),waypoint);
        drawActive(g,mc,Math.round(w-METRIC_WIDTH*scale-6), h/2);
        drawNotifications(g,mc);
    }

    private static void metric(GuiGraphics graphics, Minecraft client, Widget widget,
                               int x, int y, int width, String label, String value) {
        if (!beginProjected(graphics, widget, x, y, width, METRIC_HEIGHT,
                DashHud.scale(graphics.guiWidth(),graphics.guiHeight()))) return;
        try {
            Font font = DashTypography.font(client.font);
            var b = HudCanvas.begin(graphics,font,0,0,width,METRIC_HEIGHT,1);
            b.surface(0,0,width,METRIC_HEIGHT);
            b.icon(widget==Widget.CPS ? Icon.FULL : Icon.PIN,4,2,b.accent());
            b.text(label,17,3,HudCanvas.MUTED);
            String amount = DashHud.fit(font,value,width-27-b.measure(label));
            b.text(amount,width-b.measure(amount)-6,3,HudCanvas.WHITE,true);
            b.flush();
        } finally { end(graphics); }
    }

    private static void drawActive(GuiGraphics g, Minecraft mc, int x, int y) {
        if (activeCount == 0 || !enabled(Widget.ACTIVE_MODULES)) return;
        int overflow = activeCount - visibleActiveCount;
        int n = visibleActiveCount + (overflow>0 ? 1 : 0);
        int height = DashHud.listHeight(n);
        if (!beginProjected(g,Widget.ACTIVE_MODULES,x,y,METRIC_WIDTH,height,DashHud.scale(g.guiWidth(),g.guiHeight()))) return;
        try {
            var font = DashTypography.font(mc.font);
            var b = HudCanvas.begin(g,font,0,0,METRIC_WIDTH,height,1);
            b.header(text("Активні","Активны","Enabled"),Icon.ELEMENTS,0,0,METRIC_WIDTH,n*DashHud.rowHeight());
            for (int i=0;i<n;i++) {
                int top = DashHud.LIST_TOP+i*DashHud.rowHeight();
                b.icon(i<visibleActiveCount ? ACTIVE_ICONS[i] : Icon.GRID,5,top-1,b.accent());
                b.text(DashHud.fit(font,i<visibleActiveCount ? ACTIVE_NAMES[i] : activeOverflow,METRIC_WIDTH-21),
                        17,top,HudCanvas.WHITE);
            }
            b.flush();
        } finally { end(g); }
    }

    private static void drawNotifications(GuiGraphics g, Minecraft mc) {
        if (noticeCount==0 || !enabled(Widget.NOTIFICATIONS)) return;
        int w = 180;
        float scale = DashHud.scale(g.guiWidth(),g.guiHeight());
        float s = scale * size(Widget.NOTIFICATIONS);
        float below = enabled(Widget.INVENTORY) && !detached(Widget.INVENTORY)
                ? DashHud.inventoryY(g.guiHeight(),scale*size(Widget.INVENTORY)) : g.guiHeight()-58;
        // Protect the crosshair and hotbar on small viewports. A manually dragged stack keeps all rows.
        float safeTop = .54F * g.guiHeight();
        int count = detached(Widget.NOTIFICATIONS) ? noticeCount :
                Math.clamp((int)((below-safeTop-3) / (20*s)), 1, noticeCount);
        int h = count * 20;
        float top = Math.max(safeTop, Math.min(.676F*g.guiHeight()-h*s*.5F,below-h*s-3));
        if (!beginProjected(g,Widget.NOTIFICATIONS,(g.guiWidth()-w*s)*.5F,top,w,h,scale)) return;
        try {
            Font f = DashTypography.font(mc.font);
            long now = System.nanoTime();
            for (int row=0; row<count; row++) {
                int i = noticeCount - count + row;
                Notice n = NOTICES[i];
                long age = now-n.started();
                float a = Mth.clamp(Math.min(age/140_000_000F,(NOTICE_DURATION-age)/220_000_000F),0,1);
                if (a<=.01F) continue;
                String label = DashHud.fit(f,n.title(),86);
                int labelWidth = DashUIRenderer.width(f,label);
                String detail = DashHud.fit(f,n.detail(),w-32-labelWidth);
                int width = Math.min(w,30+labelWidth+DashUIRenderer.width(f,detail));
                int x = (w-width)/2, y = row*20+Math.round(2*(1-a));
                var b=HudCanvas.begin(g,f,x,y,width,17,a);
                b.surface(x,y,width,17);
                b.icon(n.icon(),x+5,y+4,b.accent());
                b.text(detail,x+18,y+5,HudCanvas.MUTED);
                b.text(label,x+width-6-labelWidth,y+5,HudCanvas.WHITE,true);
                b.flush();
            }
        } finally { end(g); }
    }
}
