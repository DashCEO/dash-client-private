package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

/** Dash's settings surface. Rendering and input stay separate from the real module implementations. */
public final class DashDashboardScreen extends Screen implements DashBindInput.KeyCapture {
    private static final int TEXT = 0xFFF2F2F2, MUTED = 0xFF85878C, DIM = 0xFF6B6D71;
    private static final int EDGE = 0xFF34363A, PANEL = 0xFF18191B, CONTROL = 0xFF202124;
    private static final int[] COLORS = {0xFF3358D4, 0xFF7855D9, 0xFFDB4F86, 0xFF4FC4E0,
            0xFF2FA679, 0xFFED9B35, 0xFFECEEF3, 0xFF66717F};
    private static final DashHudLayout.Widget[] ELEMENTS = DashHudLayout.Widget.values();
    private static final DashLanguage[] LANGUAGES = DashLanguage.values();
    private static final Nav[] NAV = Nav.values();
    private static final Nav[] LAN_NAV = { Nav.ALL, Nav.MOVEMENT, Nav.RENDER, Nav.VISUAL, Nav.CLIENT,
            Nav.CONFIGS, Nav.FRIENDS, Nav.WAYPOINTS, Nav.SETTINGS, Nav.SEARCH };
    private static final List<String> THEMES = List.of("Obsidian", "Lavender", "Cyberpunk", "Midnight", "Oceanic", "Ember", "Forest", "Rose", "Mono");
    private static final String VERSION = FabricLoader.getInstance().getModContainer("dash-client")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("1.21.11");
    private final Screen parent;
    private final long opened = System.nanoTime();
    private final List<ModuleRow> modules = new ArrayList<>(), results = new ArrayList<>();
    private List<DashModuleSettings.Control> controls = List.of();
    private int displayedWardenStyle = -1;
    private int controlsHeight;
    private float[] controlToggles = new float[0];
    private float blurToggle = -1;
    private final Hit[] hits = new Hit[300];
    private final float[] elementToggles = new float[ELEMENTS.length];
    private Font uiFont;
    private EditBox search, input;
    private Nav category = Nav.ALL;
    private ModuleRow selected;
    private boolean favoritesOnly, wide;
    private int compactSection, moduleOffset, settingScroll, previewScroll, hudOffset, navOffset;
    private int panelWidth, panelHeight, contentX, railWidth, bodyY, hitCount;
    private float scale, panelLeft, panelTop, progress, fontScale, hoverStep;
    private int accent, lastMouseX, lastMouseY;
    private int layoutWidth = -1, layoutHeight = -1;
    private float layoutScale = -1;
    private Rect functionBounds = Rect.EMPTY, previewBounds = Rect.EMPTY, elementsBounds = Rect.EMPTY;
    private Rect searchBounds = Rect.EMPTY, settingClip = Rect.EMPTY, hudClip = Rect.EMPTY;
    private Rect clip, popupBounds = Rect.EMPTY;
    private Popup popup = Popup.NONE;
    private Popup drawnPopup = Popup.NONE;
    private long popupOpened;
    private float layerOpacity = 1;
    private int popupHitStart;
    private List<String> popupValues = List.of();
    private int popupControl = -1, popupOffset, popupX, popupY, popupWidth;
    private KeyMapping captureKey;
    private Action dragging;
    private int dragData, dragLeft, dragRight;
    private float dragAmount;
    private long frameTime, closeAt;
    private String tooltip, notice = "";
    private long noticeUntil;

    public DashDashboardScreen() { this(null); }
    DashDashboardScreen(Screen parent) {
        super(Component.literal("Dash Client"));
        this.parent = parent;
        for (int i = 0; i < hits.length; i++) hits[i] = new Hit();
    }

    @Override protected void init() {
        uiFont = DashTypography.font(font);
        DashGuiPreferences.load();
        String previous = search == null ? "" : search.getValue();
        search = addWidget(new EditBox(uiFont, 0, 0, 120, 16, searchLabel()));
        search.setBordered(false);
        search.setTextColor(TEXT);
        search.setMaxLength(64);
        search.setHint(searchLabel());
        search.setValue(previous);
        search.setResponder(value -> { filter(); if (!value.isBlank()) popup = Popup.MODULES; });
        input = addWidget(new EditBox(uiFont, 0, 0, 160, 18, Component.literal("Value")));
        input.setBordered(false);
        input.setTextColor(TEXT);
        input.setMaxLength(96);
        input.visible = false;
        if (modules.isEmpty()) {
            for (var module : DashClientClient.dashboardModules()) {
                if (parent instanceof MirrorViewer && !DashClientClient.localModule(module)) continue;
                modules.add(new ModuleRow(module));
            }
            for (int i = 0; i < ELEMENTS.length; i++) elementToggles[i] = DashHudLayout.enabled(ELEMENTS[i]) ? 1 : 0;
        }
        layoutWidth = -1;
        layout();
        filter();
        if (selected != null && (selected.module.id().equals("Atmosphere") || selected.module.id().equals("Auto Warden"))) refreshModuleControls();
    }

    private void filter() {
        results.clear();
        String query = search.getValue().strip().toLowerCase(Locale.ROOT);
        for (ModuleRow row : modules) {
            var module = row.module;
            boolean categoryMatch = category == Nav.ALL || !query.isEmpty() || category.matches(module.category());
            if (categoryMatch && (!favoritesOnly || DashAppearance.isFavorite(module.id()))
                    && (query.isEmpty() || module.id().toLowerCase(Locale.ROOT).contains(query)
                    || module.label().get().toLowerCase(Locale.ROOT).contains(query))) results.add(row);
        }
        moduleOffset = 0;
        if (!results.contains(selected)) select(results.isEmpty() ? null : results.getFirst());
        hitCount = 0;
    }

    private void select(ModuleRow row) {
        selected = row;
        displayedWardenStyle = row != null && row.module.id().equals("Auto Warden") && !WardenTeach.saving()
                ? WardenSettings.current().styleId() : -1;
        controls = row == null ? List.of() : DashModuleSettings.controls(row.module);
        controlToggles = new float[controls.size()];
        controlsHeight = 0;
        for (int i = 0; i < controls.size(); i++) {
            var control = controls.get(i);
            controlsHeight += controlHeight(control);
            if (control.kind() == DashModuleSettings.Kind.TOGGLE) controlToggles[i] = control.bool() ? 1 : 0;
        }
        settingScroll = 0;
        captureKey = null;
        closePopup();
    }

    private void layout() {
        float wanted = DashAppearance.uiScale();
        if (layoutWidth == width && layoutHeight == height && layoutScale == wanted) return;
        layoutWidth = width; layoutHeight = height; layoutScale = wanted;
        wide = width >= 600 && height >= 340;
        panelWidth = wide ? 1204 : Math.max(320, Math.min(620, (int) (width / wanted) - 16));
        panelHeight = wide ? 732 : Math.max(208, (int) (height / wanted) - 16);
        scale = Math.min(wanted, Math.min((width - 14F) / panelWidth, (height - 14F) / panelHeight));
        scale = Math.max(.2F, scale);
        panelLeft = DashTypography.snap((width - panelWidth * scale) / 2F, minecraft.getWindow().getGuiScale());
        panelTop = DashTypography.snap((height - panelHeight * scale) / 2F, minecraft.getWindow().getGuiScale());
        railWidth = wide ? 224 : 42;
        contentX = railWidth + (wide ? 32 : 28);
        bodyY = wide ? 73 : 87;
        int available = panelWidth - contentX - 14;
        int bodyHeight = panelHeight - bodyY - 14;
        int gap = 9;
        int functionWidth = wide ? (available - gap * 2) / 3 : available;
        functionBounds = new Rect(contentX, bodyY, functionWidth, bodyHeight);
        if (wide) {
            int previewX = contentX + functionWidth + gap;
            int elementsX = previewX + functionWidth + gap;
            previewBounds = new Rect(previewX, bodyY, functionWidth, bodyHeight);
            elementsBounds = new Rect(elementsX, bodyY, contentX + available - elementsX, bodyHeight);
        } else {
            previewBounds = elementsBounds = functionBounds;
        }
        int titleSpace = wide ? 316 : 18;
        int toolsSpace = wide ? 270 : 124;
        searchBounds = new Rect(contentX + titleSpace, wide ? 25 : 21,
                wide ? 296 : Math.max(36, available - titleSpace - toolsSpace - 12), wide ? 32 : 26);
        if (search != null) {
            search.setX(searchBounds.x + 22); search.setY(searchBounds.y + (wide ? 11 : 8));
            search.setWidth(Math.max(12, searchBounds.width - 28));
        }
    }

    @Override public void tick() {
        super.tick();
        if (selected == null || !selected.module.id().equals("Auto Warden")) return;
        if (WardenTeach.saving()) {
            displayedWardenStyle = -1;
            return;
        }
        if (displayedWardenStyle == WardenSettings.current().styleId() || dragging != null || captureKey != null) return;
        // Both the controls and the open style picker snapshot their options. Refresh
        // them together after a save, without interrupting text edits or other menus.
        boolean styleOpen = popup == Popup.CHOICE && controls.get(popupControl).id().equals("warden.style");
        if (popup != Popup.NONE && !styleOpen) return;
        int scroll = settingScroll;
        refreshModuleControls();
        settingScroll = scroll;
        if (styleOpen) {
            for (int i = 0; i < controls.size(); i++) {
                if (!controls.get(i).id().equals("warden.style")) continue;
                popup = Popup.CHOICE;
                popupControl = i;
                popupValues = controls.get(i).options();
                popupOffset = Math.max(0, controls.get(i).index() - 3);
                break;
            }
        }
    }

    @Override public void renderBackground(GuiGraphics graphics, int x, int y, float delta) {}

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        layout();
        long now = System.nanoTime();
        long duration = (long) (210_000_000L / Math.max(.2F, DashAppearance.animationScale()));
        float opening = ease(Mth.clamp((now - opened) / (float) duration, 0, 1));
        float closing = closeAt == 0 ? 0 : ease(Mth.clamp((now - closeAt) / (float) duration, 0, 1));
        progress = opening * (1 - closing);
        if (closing >= 1) { minecraft.setScreen(parent); return; }
        hoverStep = frameTime == 0 ? 1 : 1 - (float) Math.exp(-Math.min(.1, (now - frameTime) * 1E-9) * 16);
        frameTime = now;
        fontScale = DashAppearance.fontScale() * .96F;
        accent = DashAppearance.menuAccent();
        lastMouseX = (int) localX(mouseX); lastMouseY = (int) localY(mouseY);
        hitCount = 0; tooltip = null; clip = null;
        if (Dash2DRenderer.backdropBlur(DashAppearance.blur()) && minecraft.level != null) renderBlurredBackground(graphics);
        graphics.fill(0, 0, width, height, alpha(0xA0060709));
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(panelLeft, panelTop + (1 - progress) * 9).scale(scale);
            float glow = DashAppearance.Metric.GLOW.value();
            if (glow > .001F) Dash2DRenderer.glow(graphics, 0, 0, panelWidth, panelHeight,
                    DashAppearance.cornerRadius() + 7, 12 + glow * 10, alpha(0x66000000));
            int surface = DashAppearance.glass() ? 0xE618191C : 0xFF151619;
            DashShape.frame(graphics, 0, 0, panelWidth, panelHeight, DashAppearance.cornerRadius() + 8,
                    alpha(0xFF454850), alpha(DashAppearance.panel(surface)));
            drawThemeBackground(graphics, DashAppearance.panel(surface));
            rail(graphics);
            toolbar(graphics, delta);
            if (!wide) compactTabs(graphics);
            if (wide || compactSection == 0) function(graphics);
            if (wide || compactSection == 1) preview(graphics);
            if (wide || compactSection == 2) elements(graphics);
            particles(graphics, now);
            if (noticeUntil > now) {
                fill(graphics, contentX, panelHeight - 30, panelWidth - 14, panelHeight - 13, 0xF0222630, 5);
                label(graphics, notice, contentX + 7, panelHeight - 26, TEXT, panelWidth - contentX - 28);
            }
            drawPopup(graphics, delta);
            drawTooltip(graphics);
        } finally { pose.popMatrix(); }
    }

    private void rail(GuiGraphics g) {
        Rect r = new Rect(wide ? 16 : 12, wide ? 16 : 12, railWidth, panelHeight - (wide ? 32 : 24));
        panel(g, r);
        icon(g, Icon.DASH, r.x + (wide ? 16 : 12), wide ? 32 : 27, wide ? 21 : 16, accent);
        if (wide) {
            heading(g, "Dash Client", r.x + 43, 36, TEXT, railWidth - 48);
            label(g, parent instanceof MirrorViewer ? text("LAN · На цьому ПК", "LAN · На этом ПК", "LAN · Local view")
                    : "Client Categories", r.x + 16, 86, MUTED, railWidth - 24);
        }
        int top = wide ? 108 : 61;
        int step = wide ? 32 : 26;
        Nav[] navigation = parent instanceof MirrorViewer ? LAN_NAV : NAV;
        int visible = wide ? navigation.length : Math.max(1, (panelHeight - 115) / step);
        navOffset = wide ? 0 : Mth.clamp(navOffset, 0, Math.max(0, navigation.length - visible));
        int settingsStart = Nav.CONFIGS.ordinal();
        int settingsFooter = Nav.SETTINGS.ordinal();
        for (int row = navOffset; row < Math.min(navigation.length, navOffset + visible); row++) {
            Nav nav = navigation[row];
            int i = nav.ordinal();
            int y = wide && i >= settingsStart
                    ? (i < settingsFooter ? 384 + (i - settingsStart) * step : 548 + (i - settingsFooter) * step)
                    : top + (row - navOffset) * step;
            if (wide && i == settingsStart) label(g, "Settings", r.x + 16, 363, MUTED, railWidth - 24);
            boolean selectedNav = nav == category;
            int rowHeight = wide ? 27 : 25;
            boolean hover = inside(lastMouseX, lastMouseY, r.x + 7, y, r.right() - 7, y + rowHeight);
            if (selectedNav || hover) fill(g, r.x + 7, y, r.right() - 7, y + rowHeight,
                    selectedNav ? 0xFF202020 : 0xFF161616, 8);
            if (selectedNav) fill(g, r.x + 7, y + 7, r.x + 9, y + 18, borderAccent(), 1);
            icon(g, nav.icon, r.x + 15, y + 8, 13, wide || selectedNav ? TEXT : MUTED);
            if (wide) {
                heading(g, nav.label(), r.x + 40, y + 9, TEXT, railWidth - 60);
                if (i < settingsStart && selectedNav) pill(g, Integer.toString(results.size()), r.right() - 27, y + 7);
            } else if (hover) tooltip = nav.label();
            hit(Action.NAVIGATE, i, r.x + 7, y, r.right() - 7, y + rowHeight);
        }
        int footer = panelHeight - (wide ? 70 : 57);
        DashShape.frame(g, r.x + 8, footer, r.right() - 8, panelHeight - 21, 11, alpha(EDGE), alpha(0xFF141414));
        icon(g, Icon.DASH, r.x + 17, footer + (wide ? 16 : 10), 15, accent);
        hit(Action.TOOLS, 0, r.x + 8, footer, r.right() - 8, panelHeight - 21);
        if (inside(lastMouseX, lastMouseY, r.x + 8, footer, r.right() - 8, panelHeight - 21))
            tooltip = text("Інструменти клієнта", "Инструменты клиента", "Client tools");
        if (wide) {
            heading(g, "Dash Client", r.x + 43, footer + 11, TEXT, railWidth - 53);
            label(g, "v" + VERSION + " · Fabric 1.21.11", r.x + 43, footer + 27, MUTED, railWidth - 53);
        }
    }

    private void toolbar(GuiGraphics g, float delta) {
        panel(g, new Rect(contentX, wide ? 17 : 12, panelWidth - contentX - 14, wide ? 46 : 44));
        if (wide) {
            DashShape.frame(g, contentX + 7, 23, contentX + 41, 57, 9, alpha(EDGE), alpha(CONTROL));
            icon(g, category.icon, contentX + 17, 34, 13, TEXT);
            heading(g, category.label(), contentX + 50, 36, TEXT, 150);
        }
        boolean focused = getFocused() == search;
        DashShape.frame(g, searchBounds.x, searchBounds.y, searchBounds.right(), searchBounds.bottom(), 7,
                alpha(focused ? borderAccent() : EDGE), alpha(0xFF121419));
        icon(g, Icon.SEARCH, searchBounds.x + 10, searchBounds.y + (wide ? 11 : 8), 11, MUTED);
        hit(Action.SEARCH, 0, searchBounds.x, searchBounds.y, searchBounds.right(), searchBounds.bottom());
        if (progress > .3F) search.render(g, lastMouseX, lastMouseY, delta);
        int size = wide ? 32 : 25;
        int x = panelWidth - 14 - 5 - size * 4 - 6 * 3;
        tool(g, x, size, Icon.STAR, Action.FAVORITES, favoritesOnly, text("Обране", "Избранное", "Favorites"));
        tool(g, x + size + 6, size, Icon.LANGUAGE, Action.LANGUAGE, false, HudSettings.language().displayName());
        tool(g, x + 2 * (size + 6), size, Icon.PALETTE, Action.THEME, false, DashAppearance.menuThemeName());
        tool(g, x + 3 * (size + 6), size, Icon.FULL, Action.FULLSCREEN, minecraft.getWindow().isFullscreen(),
                text("На весь екран", "Полный экран", "Fullscreen"));
    }

    private void tool(GuiGraphics g, int x, int size, Icon icon, Action action, boolean active, String hint) {
        int y = wide ? 25 : 20, height = wide ? 32 : 28;
        boolean hover = inside(lastMouseX, lastMouseY, x, y, x + size, y + height);
        DashShape.frame(g, x, y, x + size, y + height, 10, alpha(EDGE), alpha(active ? 0xFF292929 : hover ? 0xFF252525 : CONTROL));
        icon(g, icon, x + (size - 12) / 2, y + (height - 12) / 2, 12, active ? controlAccent() : TEXT);
        hit(action, 0, x, y, x + size, y + height);
        if (hover) tooltip = hint;
    }

    private void compactTabs(GuiGraphics g) {
        int w = (panelWidth - contentX - 22) / 3;
        for (int i = 0; i < 3; i++) {
            int x = contentX + i * (w + 4);
            fill(g, x, 62, x + w, 81, i == compactSection ? 0xFF2A3040 : CONTROL, 5);
            label(g, i == 0 ? "Function" : i == 1 ? "Preview" : "Elements", x + 6, 68, TEXT, w - 12);
            hit(Action.COMPACT_PAGE, i, x, 62, x + w, 81);
        }
    }

    private void function(GuiGraphics g) {
        Rect r = functionBounds;
        panel(g, r);
        sectionHeader(g, r, "Function", Icon.COMBAT, selected == null ? null : selected.module.enabled().getAsBoolean());
        int x = r.x + 12, right = r.right() - 12;
        int pickerY = r.y + 39;
        field(g, x, pickerY, right, pickerY + 30);
        if (selected != null) {
            icon(g, moduleIcon(selected.module.category()), x + 8, pickerY + 9, 12, MUTED);
            label(g, selected.module.label().get(), x + 28, pickerY + 10, TEXT, right - x - 46);
        } else label(g, text("Немає відповідних модулів", "Нет подходящих модулей", "No matching modules"), x + 9, pickerY + 10, MUTED, right - x - 20);
        chevron(g, right - 12, pickerY + 13, popup == Popup.MODULES);
        hit(Action.MODULE_PICKER, 0, x, pickerY, right, pickerY + 30);
        if (selected == null) return;
        boolean small = r.height < 310;
        if (!small) wrap(g, DashModuleSettings.description(selected.module), x, pickerY + 39, right - x, MUTED, 2);
        int footer = r.bottom() - 68;
        int settingsY = pickerY + (small ? 37 : 72);
        settingClip = new Rect(x, settingsY, right - x,
                Math.max(1, (small ? r.bottom() - 9 : footer - 6) - settingsY));
        int groupHeight = selected.module.id().equals("No Render") ? 24 : 0;
        int total = controlsHeight + groupHeight + (small ? 100 : 0);
        settingScroll = Mth.clamp(settingScroll, 0, Math.max(0, total - settingClip.height));
        scissor(g, settingClip);
        int y = settingClip.y - settingScroll;
        if (small) {
            wrap(g, DashModuleSettings.description(selected.module), x, y + 2, right - x, MUTED, 2);
            y += 30;
        }
        if (groupHeight > 0) {
            heading(g, text("Ефекти", "Эффекты", "Effects"), x, y + 3, MUTED, right - x);
            y += groupHeight;
        }
        if (controls.isEmpty()) {
            wrap(g, selected.module.configure() != null
                    ? text("Відкрий детальні налаштування модуля нижче.", "Открой подробные настройки модуля ниже.", "Open this module's detailed settings below.")
                    : text("Цей модуль керується перемикачем угорі.", "Этот модуль управляется переключателем сверху.", "This module uses the toggle above."),
                    x + 1, y + 8, right - x - 8, MUTED, 3);
        }
        for (int i = 0; i < controls.size(); i++) {
            var c = controls.get(i);
            int h = controlHeight(c);
            if (y + h >= settingClip.y && y < settingClip.bottom()) drawControl(g, c, i, x, y, right);
            y += h;
        }
        if (small) selectedFooter(g, x, y + 8, right);
        unscissor(g);
        scrollbar(g, r.right() - 6, settingClip.y, settingClip.height, total, settingClip.height, settingScroll);
        if (small) return;
        g.fill(x, footer - 3, right, footer - 2, alpha(EDGE));
        selectedFooter(g, x, footer, right);
    }

    private void selectedFooter(GuiGraphics g, int x, int footer, int right) {
        KeyMapping binding = DashModuleBindings.bindingFor(selected.module);
        label(g, text("Гаряча клавіша", "Горячая клавиша", "Keybind"), x, footer + 5, MUTED, 90);
        String key = captureKey != null && captureKey == binding ? text("Натисни клавішу…", "Нажми клавишу…", "Press a key…")
                : binding == null ? "—" : binding.getTranslatedKeyMessage().getString();
        button(g, x + Math.min(100, (right - x) / 2), footer, right, footer + 24, key, null, Action.KEY_CAPTURE, 0);
        if (selected.module.configure() != null) button(g, x, footer + 32, right, footer + 56,
                text("Детальні налаштування", "Подробные настройки", "Detailed settings"), Icon.SLIDERS, Action.CONFIGURE, 0);
    }

    private int controlHeight(DashModuleSettings.Control c) { return c.kind() == DashModuleSettings.Kind.TOGGLE ? 34 : 53; }

    private void drawControl(GuiGraphics g, DashModuleSettings.Control c, int index, int x, int y, int right) {
        label(g, c.label(), x, y + 3, TEXT, right - x - (c.kind() == DashModuleSettings.Kind.TOGGLE ? 42 : 5));
        if (!c.description().isEmpty()) label(g, c.description(), x, y + 17, MUTED, right - x - 7);
        switch (c.kind()) {
            case TOGGLE -> {
                controlToggles[index] = Mth.lerp(hoverStep, controlToggles[index], c.bool() ? 1 : 0);
                drawSwitch(g, right - 27, y + 6, controlToggles[index]);
                hit(Action.SETTING_TOGGLE, index, x, y, right, y + 32);
            }
            case SLIDER -> {
                float amount = (float) ((c.number() - c.min()) / Math.max(.000001, c.max() - c.min()));
                if (dragging == Action.SETTING_SLIDER && dragData == index) amount = dragAmount;
                String value = format(c.min() + amount * (c.max() - c.min()));
                if (c.id().equals("atmosphere.transition")) value += " s";
                else if (c.id().startsWith("atmosphere.") && c.max() == 100) value += "%";
                slider(g, x, y + 34, right, amount, value, Action.SETTING_SLIDER, index);
            }
            case CHOICE, MULTISELECT -> {
                String value;
                if (c.kind() == DashModuleSettings.Kind.CHOICE) value = c.options().get(Mth.clamp(c.index(), 0, c.options().size() - 1));
                else {
                    StringBuilder names = new StringBuilder();
                    for (int j = 0; j < c.options().size(); j++) if ((c.selectionMask() & 1 << j) != 0) {
                        if (!names.isEmpty()) names.append(", ");
                        names.append(c.options().get(j));
                    }
                    value = names.isEmpty() ? text("Не вибрано", "Не выбрано", "None selected") : names.toString();
                }
                field(g, x, y + 29, right, y + 51);
                label(g, value, x + 8, y + 36, TEXT, right - x - 25);
                chevron(g, right - 12, y + 38, popupControl == index && popup != Popup.NONE);
                hit(c.kind() == DashModuleSettings.Kind.CHOICE ? Action.SETTING_CHOICE : Action.SETTING_MULTI,
                        index, x, y + 29, right, y + 51);
            }
            case COLOR -> colorField(g, x, y + 29, right, y + 51, c.color(), Action.SETTING_COLOR, index);
            case TEXT -> {
                field(g, x, y + 29, right, y + 51);
                if (captureKey != null && captureKey == ElytraSwap.keyFor(c.id())) {
                    label(g, text("Натисни клавішу…", "Нажми клавишу…", "Press a key…"), x + 8, y + 36, TEXT, right - x - 16);
                    break;
                }
                String emptyText = c.id().startsWith("helper.") ? text("Невідомо", "Неизвестно", "Unknown")
                        : text("Автоматично", "Автоматически", "Automatic");
                label(g, c.text().isBlank() ? emptyText : c.text(),
                        x + 8, y + 36, c.text().isBlank() ? DIM : TEXT, right - x - 16);
                hit(Action.SETTING_TEXT, index, x, y + 29, right, y + 51);
            }
        }
        if (inside(lastMouseX, lastMouseY, x, y, right, y + 24) && !c.description().isBlank()) tooltip = c.description();
    }

    private void preview(GuiGraphics g) {
        Rect r = previewBounds;
        panel(g, r); sectionHeader(g, r, "Preview", Icon.PREVIEW, null);
        int x = r.x + 12, right = r.right() - 12;
        Rect view = new Rect(x, r.y + 35, right - x, r.height - 43);
        previewScroll = Mth.clamp(previewScroll, 0, Math.max(0, 530 - view.height));
        scissor(g, view);
        int y = view.y - previewScroll;
        rowTitle(g, text("Розкладка прев'ю", "Раскладка превью", "Preview layout"), x, y);
        label(g, text("Виберіть розкладку для перегляду.", "Выберите раскладку для просмотра.", "Select a layout for the preview."), x, y + 16, MUTED, right - x);
        choiceField(g, x, y + 33, right, DashGuiPreferences.previewLayout() == 0
                ? text("Компактна", "Компактная", "Compact") : text("Розгорнута", "Развёрнутая", "Comfortable"), Action.PREVIEW_LAYOUT, 0);
        y += 68;
        rowTitle(g, text("Режим відображення", "Режим отображения", "Display mode"), x, y);
        label(g, text("Прозорість елементів меню.", "Прозрачность элементов меню.", "Choose the panel display mode."), x, y + 16, MUTED, right - x);
        int half = (right - x - 4) / 2;
        segment(g, x, y + 33, x + half, y + 55, text("Звичайний", "Обычный", "Normal"), !DashAppearance.glass(), Action.DISPLAY_MODE, 0);
        segment(g, x + half + 4, y + 33, right, y + 55, text("Прозорий", "Прозрачный", "Transparent"), DashAppearance.glass(), Action.DISPLAY_MODE, 1);
        y += 68;
        rowTitle(g, text("Колір клієнта", "Цвет клиента", "Client accent"), x, y);
        label(g, text("Акцентний колір інтерфейсу.", "Акцентный цвет интерфейса.", "Accent color for the interface."), x, y + 16, MUTED, right - x);
        colorField(g, x, y + 33, right, y + 55, DashAppearance.menuAccentTarget(), Action.ACCENT_COLOR, 0);
        y += 68;
        rowTitle(g, text("Де застосувати акцент", "Где применять акцент", "Apply accent to"), x, y);
        label(g, text("Виберіть елементи інтерфейсу.", "Выберите элементы интерфейса.", "Choose which elements use the accent."), x, y + 16, MUTED, right - x);
        int third = (right - x - 8) / 3;
        String[] labels = {text("Кнопки", "Кнопки", "Controls"), text("Контури", "Контуры", "Borders"), text("Текст", "Текст", "Text")};
        boolean[] enabled = {DashGuiPreferences.accentControls(), DashGuiPreferences.accentBorders(), DashGuiPreferences.accentText()};
        for (int i = 0; i < 3; i++) segment(g, x + i * (third + 4), y + 33,
                i == 2 ? right : x + i * (third + 4) + third, y + 55, labels[i], enabled[i], Action.ACCENT_GROUP, i);
        y += 68;
        rowTitle(g, text("Інтенсивність світіння", "Интенсивность свечения", "Glow intensity"), x, y);
        slider(g, x, y + 20, right, metricAmount(DashAppearance.Metric.GLOW, Action.GLOW),
                percentage(DashAppearance.Metric.GLOW.value()), Action.GLOW, 0);
        y += 45;
        rowTitle(g, text("Тон панелей", "Оттенок панелей", "Panel tint"), x, y);
        colorField(g, x, y + 15, right, y + 37, DashAppearance.menuBackground(), Action.TINT_COLOR, 0);
        y += 48;
        label(g, text("Розмиття фону", "Размытие фона", "Background blur"), x, y + 3, TEXT, right - x - 34);
        float blurTarget = DashAppearance.blur() ? 1 : 0;
        blurToggle = blurToggle < 0 ? blurTarget : Mth.lerp(hoverStep, blurToggle, blurTarget);
        drawSwitch(g, right - 27, y + 3, blurToggle);
        hit(Action.BLUR, 0, x, y, right, y + 23);
        y += 31;
        rowTitle(g, text("Непрозорість панелей", "Непрозрачность панелей", "Panel opacity"), x, y);
        slider(g, x, y + 19, right, metricAmount(DashAppearance.Metric.OPACITY, Action.PANEL_OPACITY),
                percentage(DashAppearance.panelOpacity()), Action.PANEL_OPACITY, 0);
        previewSample(g, x, y + 48, right);
        unscissor(g);
        scrollbar(g, r.right() - 6, view.y, view.height, 530, view.height, previewScroll);
    }

    private void previewSample(GuiGraphics g, int x, int y, int right) {
        fill(g, x, y, right, y + 52, DashAppearance.glass() ? 0x8030343C : 0xFF1C2028, 8);
        int inset = DashGuiPreferences.previewLayout() == 0 ? 8 : 15;
        icon(g, Icon.DASH, x + inset, y + 11, 16, controlAccent());
        String name = minecraft.player == null ? "Dash Client" : NameProtect.isEnabled() ? "Dash Player" : minecraft.player.getName().getString();
        label(g, name, x + inset + 23, y + 10, TEXT, right - x - inset - 33);
        int ping = 0;
        if (minecraft.player != null && minecraft.getConnection() != null) {
            var info = minecraft.getConnection().getPlayerInfo(minecraft.player.getUUID());
            if (info != null) ping = Math.max(0, info.getLatency());
        }
        label(g, Math.max(0, minecraft.getFps()) + " FPS   ·   " + ping + " ms", x + inset + 23, y + 27, MUTED, right - x - inset - 32);
        fill(g, x + inset, y + 43, right - inset, y + 45, controlAccent(), 1);
    }

    private void elements(GuiGraphics g) {
        Rect r = elementsBounds;
        panel(g, r); sectionHeader(g, r, "Elements", Icon.ELEMENTS, null);
        int x = r.x + 12, right = r.right() - 12;
        boolean small = r.height < 190;
        int listTop = r.y + (small ? 36 : 82);
        int listHeight = Math.max(1, Math.min(146, r.height - (small ? 97 : 170)));
        int footer = small ? r.bottom() - 54 : listTop + listHeight + 8;
        if (!small && footer + 72 > r.bottom() - 5) footer = r.bottom() - 77;
        hudClip = new Rect(x, listTop, right - x, Math.max(1, Math.min(listHeight, footer - listTop - 6)));
        if (!small) {
            label(g, text("Відображення елементів", "Отображение элементов", "Visible elements"), x, r.y + 38, TEXT, right - x);
            label(g, text("Налаштуйте елементи HUD.", "Настройте элементы HUD.", "Configure HUD elements."), x, r.y + 54, MUTED, right - x);
        }
        int visible = Math.max(1, hudClip.height / 28);
        hudOffset = Mth.clamp(hudOffset, 0, Math.max(0, ELEMENTS.length - visible));
        scissor(g, hudClip);
        for (int i = hudOffset; i < Math.min(ELEMENTS.length, hudOffset + visible + 1); i++) {
            int y = hudClip.y + (i - hudOffset) * 28;
            boolean hover = inside(lastMouseX, lastMouseY, x, y, right, y + 24);
            fill(g, x, y, right - 30, y + 24, hover ? 0xFF24272D : CONTROL, 5);
            icon(g, Icon.ELEMENTS, x + 7, y + 7, 10, MUTED);
            label(g, ELEMENTS[i].label(), x + 24, y + 8, TEXT, right - x - 90);
            elementToggles[i] = Mth.lerp(hoverStep, elementToggles[i], DashHudLayout.enabled(ELEMENTS[i]) ? 1 : 0);
            drawSwitch(g, right - 61, y + 6, elementToggles[i]);
            hit(Action.TOGGLE_ELEMENT, i, x, y, right - 30, y + 24);
            button(g, right - 26, y, right, y + 24, "", Icon.SLIDERS, Action.EDIT_ELEMENT, i);
        }
        unscissor(g);
        scrollbar(g, r.right() - 6, hudClip.y, hudClip.height, ELEMENTS.length * 28, visible * 28, hudOffset * 28);
        button(g, x, footer, right, footer + 22, text("Скинути позиції", "Сбросить позиции", "Reset positions"), Icon.PIN, Action.RESET_POSITIONS, 0);
        if (small) {
            button(g, x, footer + 27, right, footer + 49, text("Редактор HUD", "Редактор HUD", "HUD editor"), Icon.FULL, Action.HUD_EDITOR, 0);
            return;
        }
        int half = (right - x - 6) / 2;
        button(g, x, footer + 28, x + half, footer + 50, text("Редактор HUD", "Редактор HUD", "HUD editor"), Icon.FULL, Action.HUD_EDITOR, 0);
        button(g, x + half + 6, footer + 28, right, footer + 50, text("Акцент", "Акцент", "Accent"), Icon.PALETTE, Action.HUD_ACCENT, 0);
        button(g, x, footer + 55, right, footer + 72, text("Детальні налаштування", "Подробные настройки", "Detailed settings"), Icon.SLIDERS, Action.APPEARANCE, 0);
    }

    private void drawPopup(GuiGraphics g, float delta) {
        popupHitStart = hitCount;
        if (drawnPopup != popup) {
            drawnPopup = popup;
            popupOpened = System.nanoTime();
        }
        float previous = layerOpacity;
        if (popup != Popup.NONE) layerOpacity = .25F + .75F * ease(Mth.clamp(
                (System.nanoTime() - popupOpened) * DashAppearance.animationScale() / 130_000_000F, 0, 1));
        try { drawPopupContents(g, delta); }
        finally { layerOpacity = previous; }
    }

    private void drawPopupContents(GuiGraphics g, float delta) {
        if (popup == Popup.NONE) { input.visible = false; return; }
        if (popup == Popup.MODULES) { drawModulesPopup(g); return; }
        if (popup == Popup.TEXT || popup == Popup.COLOR) { drawInputPopup(g, delta); return; }
        List<String> options = popupOptions();
        int visible = Math.min(7, Math.max(1, options.size()));
        popupOffset = Mth.clamp(popupOffset, 0, Math.max(0, options.size() - visible));
        int h = visible * 26 + 8;
        popupBounds = clampPopup(popupX, popupY, popupWidth, h);
        popupFrame(g, popupBounds);
        for (int i = popupOffset; i < Math.min(options.size(), popupOffset + visible); i++) {
            int y = popupBounds.y + 4 + (i - popupOffset) * 26;
            boolean on = popupSelected(i);
            if (on || inside(lastMouseX, lastMouseY, popupBounds.x + 4, y, popupBounds.right() - 4, y + 24))
                fill(g, popupBounds.x + 4, y, popupBounds.right() - 4, y + 24, on ? 0xFF2A334B : 0xFF24272F, 5);
            label(g, (popup == Popup.MULTI ? (on ? "✓  " : "○  ") : "") + options.get(i),
                    popupBounds.x + 11, y + 8, on ? TEXT : MUTED, popupBounds.width - 24);
            hit(Action.POPUP_SELECT, i, popupBounds.x + 4, y, popupBounds.right() - 4, y + 24);
        }
        scrollbar(g, popupBounds.right() - 5, popupBounds.y + 5, h - 10, options.size() * 26, visible * 26, popupOffset * 26);
    }

    private void drawModulesPopup(GuiGraphics g) {
        int visible = Math.max(1, Math.min(8, (panelHeight - 110) / 35));
        moduleOffset = Mth.clamp(moduleOffset, 0, Math.max(0, results.size() - visible));
        int h = Math.max(36, Math.min(visible, Math.max(1, results.size())) * 35 + 8);
        popupBounds = clampPopup(functionBounds.x + 12, functionBounds.y + 74, functionBounds.width - 24, h);
        popupFrame(g, popupBounds);
        if (results.isEmpty()) label(g, text("Нічого не знайдено", "Ничего не найдено", "No matches"), popupBounds.x + 9, popupBounds.y + 13, MUTED, popupBounds.width - 18);
        for (int i = moduleOffset; i < Math.min(results.size(), moduleOffset + visible); i++) {
            ModuleRow row = results.get(i);
            int y = popupBounds.y + 4 + (i - moduleOffset) * 35;
            int x = popupBounds.x + 5, right = popupBounds.right() - 6;
            boolean hover = inside(lastMouseX, lastMouseY, x, y, right, y + 32);
            row.hover = Mth.lerp(hoverStep, row.hover, hover ? 1 : 0);
            row.toggle = Mth.lerp(hoverStep, row.toggle, row.module.enabled().getAsBoolean() ? 1 : 0);
            fill(g, x, y, right, y + 32, ARGB.srgbLerp(row.hover, row == selected ? 0xFF222938 : 0xFF15181E, 0xFF292D36), 5);
            icon(g, moduleIcon(row.module.category()), x + 7, y + 10, 12, MUTED);
            label(g, row.module.label().get(), x + 26, y + 5, TEXT, right - x - 94);
            label(g, DashModuleSettings.description(row.module), x + 26, y + 20, DIM, right - x - 94);
            icon(g, Icon.STAR, right - 48, y + 11, 10, DashAppearance.isFavorite(row.module.id()) ? controlAccent() : DIM);
            drawSwitch(g, right - 29, y + 8, row.toggle);
            hit(Action.SELECT_MODULE, i, x, y, right - 56, y + 32);
            hit(Action.STAR_MODULE, i, right - 55, y, right - 33, y + 32);
            hit(Action.TOGGLE_MODULE, i, right - 32, y, right, y + 32);
        }
        scrollbar(g, popupBounds.right() - 4, popupBounds.y + 5, h - 10, results.size() * 35, visible * 35, moduleOffset * 35);
    }

    private void drawInputPopup(GuiGraphics g, float delta) {
        int h = popup == Popup.COLOR ? 136 : 93;
        popupBounds = clampPopup(popupX, popupY, Math.max(220, popupWidth), h);
        popupFrame(g, popupBounds);
        int x = popupBounds.x + 12, right = popupBounds.right() - 12, y = popupBounds.y + 13;
        label(g, popup == Popup.COLOR ? text("Колір · HEX", "Цвет · HEX", "Color · HEX") : controls.get(popupControl).label(), x, y, TEXT, right - x);
        if (popup == Popup.COLOR) {
            for (int i = 0; i < COLORS.length; i++) {
                int swatchX = x + i * (right - x) / COLORS.length;
                fill(g, swatchX, y + 20, swatchX + 18, y + 38, COLORS[i], 9);
                hit(Action.COLOR_SWATCH, i, swatchX - 1, y + 18, swatchX + 20, y + 40);
            }
            y += 42;
        } else y += 21;
        field(g, x, y, right, y + 24);
        input.setX(x + 8); input.setY(y + 8); input.setWidth(right - x - 16); input.visible = true;
        input.render(g, lastMouseX, lastMouseY, delta);
        int half = (right - x - 6) / 2;
        button(g, x, y + 31, x + half, y + 52, text("Застосувати", "Применить", "Apply"), null, Action.APPLY_INPUT, 0);
        button(g, x + half + 6, y + 31, right, y + 52, text("Скасувати", "Отмена", "Cancel"), null, Action.CLOSE_POPUP, 0);
    }

    private List<String> popupOptions() {
        return popupValues;
    }

    private boolean popupSelected(int index) {
        return switch (popup) {
            case LANGUAGE -> index == HudSettings.language().ordinal();
            case THEME -> popupValues.get(index).equalsIgnoreCase(HudSettings.themeName());
            case LAYOUT -> index == DashGuiPreferences.previewLayout();
            case CHOICE -> controls.get(popupControl).index() == index;
            case MULTI -> (controls.get(popupControl).selectionMask() & 1 << index) != 0;
            default -> false;
        };
    }

    private void openPopup(Popup type, Hit hit, int control) {
        popup = type; popupControl = control; popupOffset = 0;
        popupX = hit.x; popupY = hit.bottom + 4; popupWidth = hit.right - hit.x;
        popupValues = switch (type) {
            case LANGUAGE -> java.util.Arrays.stream(LANGUAGES).map(DashLanguage::displayName).toList();
            case LAYOUT -> List.of(text("Компактна", "Компактная", "Compact"), text("Розгорнута", "Развёрнутая", "Comfortable"));
            case CHOICE, MULTI -> controls.get(control).options();
            case THEME -> {
                List<String> values = new ArrayList<>(THEMES);
                values.addAll(DashAppearance.themeNames());
                values.add(0, text("Тема і градієнт…", "Тема и градиент…", "Theme & gradient…"));
                yield List.copyOf(values);
            }
            case TOOLS -> List.of(text("Графіка", "Графика", "Graphics"), "4D Lab",
                    text("Призупинити Dash", "Приостановить Dash", "Pause Dash"));
            default -> List.of();
        };
        if (type == Popup.THEME || type == Popup.LANGUAGE || type == Popup.TOOLS) popupWidth = Math.max(150, popupWidth);
        captureKey = null;
        if (type == Popup.COLOR || type == Popup.TEXT) {
            input.setMaxLength(type == Popup.COLOR ? 7 : 96);
            input.setValue(type == Popup.COLOR ? hex(control >= 0 ? controls.get(control).color()
                    : control == -2 ? DashAppearance.menuBackground() : DashAppearance.menuAccentTarget()) : controls.get(control).text());
            input.visible = true;
            setFocused(input);
            input.setCursorPosition(input.getValue().length());
        } else { input.visible = false; setFocused(null); }
    }

    private void closePopup() {
        popup = Popup.NONE; popupControl = -1;
        if (input != null) input.visible = false;
        if (getFocused() == input) setFocused(null);
    }

    private void applyInput() {
        if (popup == Popup.COLOR) {
            String value = input.getValue().strip().replace("#", "");
            if (!value.matches("[0-9a-fA-F]{6}")) { notifyStatus(text("Потрібен HEX #RRGGBB", "Нужен HEX #RRGGBB", "Enter #RRGGBB")); return; }
            int color = Integer.parseInt(value, 16) | 0xFF000000;
            if (popupControl >= 0 && !controls.get(popupControl).setValue(color)) { failed(); return; }
            if (popupControl == -1) DashAppearance.setAccent(color);
            if (popupControl == -2) DashAppearance.setBackground(color);
            if (popupControl == -3) {
                for (var element : ELEMENTS) DashHudLayout.accent(element, color);
                DashHudLayout.save();
            }
            DashAppearance.save();
        } else if (popup == Popup.TEXT && !controls.get(popupControl).setValue(input.getValue())) { failed(); return; }
        closePopup();
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (closeAt != 0) return true;
        if (captureKey != null) {
            if (InventoryBindSupport.assign(minecraft, captureKey, InputConstants.Type.MOUSE.getOrCreate(event.button()))) endKeyCapture();
            else notifyStatus(text("Ця кнопка зайнята іншим модулем Dash", "Эта кнопка занята другим модулем Dash", "This button is used by another Dash module"));
            return true;
        }
        double x = localX(event.x()), y = localY(event.y());
        MouseButtonEvent local = new MouseButtonEvent(x, y, event.buttonInfo());
        if (popup == Popup.TEXT || popup == Popup.COLOR) {
            if (input.mouseClicked(local, doubleClick)) { setFocused(input); return true; }
        }
        if (popup != Popup.NONE && !inside(x, y, popupBounds.x, popupBounds.y, popupBounds.right(), popupBounds.bottom())) {
            closePopup();
            if (inside(x, y, searchBounds.x, searchBounds.y, searchBounds.right(), searchBounds.bottom())) focusSearch();
            return true;
        }
        if (popup == Popup.NONE && search.mouseClicked(local, doubleClick)) { focusSearch(); return true; }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT && selected != null && popup == Popup.NONE
                && inside(x, y, functionBounds.x, functionBounds.y, functionBounds.right(), functionBounds.y + 76)) {
            if (selected.module.configure() != null) selected.module.configure().run();
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        for (int i = hitCount - 1; i >= (popup == Popup.NONE ? 0 : popupHitStart); i--) {
            Hit hit = hits[i];
            if (inside(x, y, hit.x, hit.y, hit.right, hit.bottom)) { activate(hit, x); return true; }
        }
        setFocused(null);
        return popup != Popup.NONE;
    }

    private void activate(Hit h, double x) {
        switch (h.action) {
            case NAVIGATE -> navigate(NAV[h.data]);
            case PAUSE -> PauseManager.pause(minecraft);
            case GRAPHICS -> minecraft.setScreen(new DashGraphicsScreen(this));
            case LAB -> minecraft.setScreen(new DashFourDimensionalScreen(this));
            case SEARCH -> focusSearch();
            case FAVORITES -> { favoritesOnly = !favoritesOnly; filter(); popup = Popup.MODULES; }
            case LANGUAGE -> openPopup(Popup.LANGUAGE, h, -1);
            case THEME -> openPopup(Popup.THEME, h, -1);
            case TOOLS -> openPopup(Popup.TOOLS, h, -1);
            case FULLSCREEN -> {
                minecraft.getWindow().toggleFullScreen();
                minecraft.options.fullscreen().set(minecraft.getWindow().isFullscreen()); minecraft.options.save();
            }
            case COMPACT_PAGE -> { compactSection = h.data; closePopup(); }
            case MODULE_PICKER -> { openPopup(Popup.MODULES, h, -1); moduleOffset = 0; }
            case SELECT_MODULE -> select(results.get(h.data));
            case STAR_MODULE -> { DashAppearance.toggleFavorite(results.get(h.data).module.id()); if (favoritesOnly) filter(); }
            case TOGGLE_MODULE -> toggleModule(results.get(h.data));
            case SELECTED_TOGGLE -> { if (selected != null) toggleModule(selected); }
            case SELECTED_STAR -> { if (selected != null) { DashAppearance.toggleFavorite(selected.module.id()); if (favoritesOnly) filter(); } }
            case CONFIGURE -> { if (selected != null && selected.module.configure() != null) selected.module.configure().run(); }
            case KEY_CAPTURE -> { if (selected != null) captureKey = DashModuleBindings.bindingFor(selected.module); closePopup(); }
            case SETTING_TOGGLE -> {
                var control = controls.get(h.data);
                if (!control.setValue(!control.bool())) failed();
                else if (minecraft.screen == this && (control.id().equals("warden.teach") || hasDependentControls())) refreshModuleControls();
            }
            case SETTING_CHOICE -> openPopup(Popup.CHOICE, h, h.data);
            case SETTING_MULTI -> openPopup(Popup.MULTI, h, h.data);
            case SETTING_TEXT -> {
                KeyMapping key = ElytraSwap.keyFor(controls.get(h.data).id());
                if (key == null) openPopup(Popup.TEXT, h, h.data);
                else { closePopup(); captureKey = key; }
            }
            case SETTING_COLOR -> openPopup(Popup.COLOR, h, h.data);
            case ACCENT_COLOR -> openPopup(Popup.COLOR, h, -1);
            case TINT_COLOR -> openPopup(Popup.COLOR, h, -2);
            case HUD_ACCENT -> openPopup(Popup.COLOR, h, -3);
            case COLOR_SWATCH -> { input.setValue(hex(COLORS[h.data])); applyInput(); }
            case APPLY_INPUT -> applyInput();
            case CLOSE_POPUP -> closePopup();
            case PREVIEW_LAYOUT -> openPopup(Popup.LAYOUT, h, -1);
            case DISPLAY_MODE -> { DashAppearance.setGlass(h.data == 1); DashAppearance.save(); }
            case ACCENT_GROUP -> { if (!DashGuiPreferences.toggleAccent(h.data)) failed(); }
            case BLUR -> { HudSettings.toggleBlur(); HudSettings.save(); }
            case SETTING_SLIDER, GLOW, PANEL_OPACITY -> {
                dragging = h.action; dragData = h.data; dragLeft = h.x; dragRight = h.right; dragTo(x);
            }
            case TOGGLE_ELEMENT -> DashHudLayout.toggle(ELEMENTS[h.data]);
            case EDIT_ELEMENT -> minecraft.setScreen(new DashHudEditor(this, ELEMENTS[h.data]));
            case RESET_POSITIONS -> { DashHudLayout.resetPositions(); notifyStatus(text("Позиції HUD скинуто", "Позиции HUD сброшены", "HUD positions reset")); }
            case HUD_EDITOR -> minecraft.setScreen(new DashHudEditor(this));
            case APPEARANCE -> minecraft.setScreen(new DashAppearanceScreen(this));
            case POPUP_SELECT -> selectPopup(h.data);
        }
    }

    private void toggleModule(ModuleRow row) {
        row.module.toggle().run();
        if (row == selected && row.module.id().equals("Atmosphere")) refreshModuleControls();
    }

    private boolean hasDependentControls() {
        return selected != null && switch (selected.module.id()) {
            case "Velocity", "SwingAnimation", "PearlTracer", "AuctionHelper", "ItemTracker", "SkyShader", "RadiusVisualizer" -> true;
            default -> false;
        };
    }

    private void refreshModuleControls() {
        dragging = null;
        int previousScroll = settingScroll;
        select(selected);
        if (hasDependentControls()) settingScroll = previousScroll;
        hitCount = 0;
    }

    private void selectPopup(int index) {
        switch (popup) {
            case LANGUAGE -> {
                HudSettings.setLanguage(LANGUAGES[index]); HudSettings.save();
                search.setHint(searchLabel());
                if (selected != null) {
                    controls = DashModuleSettings.controls(selected.module);
                    controlToggles = new float[controls.size()];
                    controlsHeight = 0;
                    for (int i = 0; i < controls.size(); i++) {
                        var control = controls.get(i);
                        controlsHeight += controlHeight(control);
                        if (control.kind() == DashModuleSettings.Kind.TOGGLE) controlToggles[i] = control.bool() ? 1 : 0;
                    }
                }
                closePopup(); filter();
            }
            case LAYOUT -> { if (!DashGuiPreferences.setPreviewLayout(index)) failed(); closePopup(); }
            case THEME -> {
                if (index == 0) {
                    closePopup();
                    minecraft.setScreen(new DashThemeGradientScreen(this));
                    return;
                }
                boolean applied = index <= THEMES.size() ? DashAppearance.selectPreset(THEMES.get(index - 1))
                        : DashAppearance.loadTheme(popupValues.get(index));
                if (!applied) failed();
                closePopup();
            }
            case TOOLS -> {
                closePopup();
                if (index == 0) minecraft.setScreen(new DashGraphicsScreen(this));
                else if (index == 1) minecraft.setScreen(new DashFourDimensionalScreen(this));
                else if (index == 2) PauseManager.pause(minecraft);
            }
            case CHOICE -> {
                var control = controls.get(popupControl);
                if (control.id().equals("warden.style") && WardenTeach.saving()) {
                    notifyStatus(WardenTeach.status());
                    return;
                }
                if (!control.setValue(index)) failed();
                closePopup();
                if (hasDependentControls() || control.id().equals("atmosphere.mode") || control.id().equals("warden.mode")
                        || control.id().equals("warden.style") || control.id().equals("trigger.style")) refreshModuleControls();
            }
            case MULTI -> { var c = controls.get(popupControl); if (!c.setValue(c.selectionMask() ^ 1 << index)) failed(); }
            default -> { }
        }
    }

    private void navigate(Nav nav) {
        closePopup();
        switch (nav) {
            case CONFIGS, FRIENDS, WAYPOINTS -> minecraft.setScreen(new DashLibraryScreen(this, nav.key));
            case SETTINGS -> minecraft.setScreen(new DashAppearanceScreen(this));
            case SEARCH -> focusSearch();
            default -> { category = nav; search.setValue(""); filter(); }
        }
    }

    private void focusSearch() { setFocused(search); search.setCursorPosition(search.getValue().length()); }
    private void dragTo(double x) {
        dragAmount = Mth.clamp((float) (x - dragLeft) / Math.max(1, dragRight - dragLeft), 0, 1);
        if (dragging == Action.GLOW) DashAppearance.Metric.GLOW.setPosition(dragAmount);
        if (dragging == Action.PANEL_OPACITY) DashAppearance.Metric.OPACITY.setPosition(dragAmount);
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging != null) { dragTo(localX(event.x())); return true; }
        var local = new MouseButtonEvent(localX(event.x()), localY(event.y()), event.buttonInfo());
        if (getFocused() == search) return search.mouseDragged(local, dx / scale, dy / scale);
        if (getFocused() == input) return input.mouseDragged(local, dx / scale, dy / scale);
        return false;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging != null) {
            if (dragging == Action.SETTING_SLIDER) {
                var c = controls.get(dragData);
                if (!c.setValue(c.min() + dragAmount * (c.max() - c.min()))) failed();
            } else DashAppearance.save();
            dragging = null;
            return true;
        }
        return super.mouseReleased(new MouseButtonEvent(localX(event.x()), localY(event.y()), event.buttonInfo()));
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical == 0 || closeAt != 0) return false;
        double x = localX(mouseX), y = localY(mouseY);
        int direction = vertical > 0 ? -1 : 1;
        if (popup == Popup.MODULES) { moduleOffset += direction * 2; return true; }
        if (popup == Popup.CHOICE || popup == Popup.MULTI || popup == Popup.THEME || popup == Popup.LANGUAGE) { popupOffset += direction; return true; }
        if (popup != Popup.NONE) return true;
        if (!wide && x < contentX) { navOffset += direction; return true; }
        if ((wide || compactSection == 0) && settingClip.contains(x, y)) { settingScroll += direction * 28; return true; }
        if ((wide || compactSection == 1) && previewBounds.contains(x, y)) { previewScroll += direction * 28; return true; }
        if ((wide || compactSection == 2) && hudClip.contains(x, y)) { hudOffset += direction; return true; }
        return false;
    }

    private void endKeyCapture() {
        captureKey = null;
        if (selected != null && selected.module.id().equals("ElytraSwap")) refreshModuleControls();
    }

    @Override public boolean captureDashKey(KeyEvent event) {
        if (captureKey == null) return false;
        if (event.key() == GLFW.GLFW_KEY_BACKSPACE || event.key() == GLFW.GLFW_KEY_DELETE) InventoryBindSupport.unbind(minecraft, captureKey);
        else if (event.key() != GLFW.GLFW_KEY_ESCAPE && !InventoryBindSupport.assign(minecraft, captureKey, event)) {
            notifyStatus(text("Ця клавіша зайнята іншим модулем Dash", "Эта клавиша занята другим модулем Dash", "This key is used by another Dash module"));
            return true;
        }
        endKeyCapture();
        return true;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (closeAt != 0) return true;
        if (captureDashKey(event)) return true;
        if (popup == Popup.COLOR || popup == Popup.TEXT) {
            if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) { applyInput(); return true; }
        }
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && popup != Popup.NONE) { closePopup(); return true; }
        if (DashClientClient.dashboardKey(event)) { onClose(); return true; }
        if (event.key() == GLFW.GLFW_KEY_K && (event.modifiers() & GLFW.GLFW_MOD_CONTROL) != 0) { closePopup(); focusSearch(); return true; }
        return super.keyPressed(event);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { if (closeAt == 0) closeAt = System.nanoTime(); }
    @Override public void removed() { DashAppearance.save(); HudSettings.save(); DashHudLayout.save(); }
    boolean compactLayout() { return !wide; }
    int visibleModules() { return results.size(); }

    private void panel(GuiGraphics g, Rect r) {
        int color = DashAppearance.glass() ? 0xD91D1E21 : 0xFF1A1B1E;
        DashShape.fill(g, r.x + 2, r.y + 2, r.right() + 2, r.bottom() + 2,
                Math.max(5, DashAppearance.cornerRadius()), alpha(0x38000000));
        DashShape.frame(g, r.x, r.y, r.right(), r.bottom(), Math.max(5, DashAppearance.cornerRadius()),
                alpha(EDGE), alpha(themed(DashAppearance.panel(color), r.x + r.width / 2F, r.y + r.height / 2F)));
    }
    private int themed(int base, float x, float y) {
        float u = Mth.clamp(x / Math.max(1, panelWidth), 0, 1);
        float v = Mth.clamp(y / Math.max(1, panelHeight), 0, 1);
        int tint = (base & 0xFF000000) | (DashAppearance.tintAt(u, v) & 0xFFFFFF);
        return ARGB.srgbLerp(DashAppearance.themeAmountAt(u, v), base, tint);
    }
    private int themeOverlay(int base, float x, float y) {
        float u = Mth.clamp(x / Math.max(1, panelWidth), 0, 1);
        float v = Mth.clamp(y / Math.max(1, panelHeight), 0, 1);
        int opacity = Math.round((base >>> 24) * DashAppearance.themeAmountAt(u, v));
        return alpha(opacity << 24 | (DashAppearance.tintAt(u, v) & 0xFFFFFF));
    }
    private void drawThemeBackground(GuiGraphics g, int base) {
        int inset = 3, w = panelWidth - 2 * inset, h = panelHeight - 2 * inset;
        if (w <= 0 || h <= 0) return;
        int radius = Math.max(1, DashAppearance.cornerRadius() + 5);
        if (DashAppearance.gradientEnabled() && DashAppearance.direction() == DashAppearance.GradientDirection.RADIAL) {
            // Four bilinear quadrants approximate a smooth radial field with a true centre and edge.
            int left = inset + radius, top = inset + radius;
            int right = panelWidth - inset - radius, bottom = panelHeight - inset - radius;
            int cx = panelWidth / 2, cy = panelHeight / 2;
            for (int row = 0; row < 2; row++) for (int col = 0; col < 2; col++) {
                int x = col == 0 ? left : cx, y = row == 0 ? top : cy;
                int x2 = col == 0 ? cx : right, y2 = row == 0 ? cy : bottom;
                Dash2DRenderer.gradient(g, x, y, x2 - x, y2 - y, 0,
                        themeOverlay(base, x, y), themeOverlay(base, x2, y),
                        themeOverlay(base, x2, y2), themeOverlay(base, x, y2));
            }
        } else {
            Dash2DRenderer.gradient(g, inset, inset, w, h, radius,
                    themeOverlay(base, inset, inset), themeOverlay(base, panelWidth - inset, inset),
                    themeOverlay(base, panelWidth - inset, panelHeight - inset), themeOverlay(base, inset, panelHeight - inset));
        }
    }
    private void particles(GuiGraphics g, long now) {
        long phase = now / 80_000_000L;
        // Stable low-contrast dust, drawn with Minecraft's batched rectangles rather than one atlas tile per speck.
        for (int i = 0; i < 120; i++) {
            int px = 10 + Math.floorMod(i * 263 + i * i * 17, Math.max(1, panelWidth - 20));
            int py = 10 + (int) Math.floorMod(i * 131L + i * i * 11L + phase / (i % 3 + 2), Math.max(1, panelHeight - 20));
            int opacity = 29 + (i * 13 % 38);
            int size = i % 17 == 0 ? 2 : 1;
            g.fill(px, py, px + size, py + size, alpha(opacity << 24 | 0xFFFFFF));
        }
    }
    private void sectionHeader(GuiGraphics g, Rect r, String title, Icon symbol, Boolean enabled) {
        icon(g, symbol, r.x + 13, r.y + 14, 13, TEXT);
        heading(g, title, r.x + 34, r.y + 15, DashGuiPreferences.accentText() ? accent : TEXT, r.width - 115);
        if (enabled != null) {
            icon(g, Icon.STAR, r.right() - 62, r.y + 15, 11,
                    selected != null && DashAppearance.isFavorite(selected.module.id()) ? controlAccent() : MUTED);
            hit(Action.SELECTED_STAR, 0, r.right() - 68, r.y + 7, r.right() - 44, r.y + 32);
            if (selected != null) { selected.toggle = Mth.lerp(hoverStep, selected.toggle, enabled ? 1 : 0); drawSwitch(g, r.right() - 38, r.y + 13, selected.toggle); }
            hit(Action.SELECTED_TOGGLE, 0, r.right() - 42, r.y + 7, r.right() - 10, r.y + 32);
        }
    }
    private void heading(GuiGraphics g, String value, int x, int y, int color, int maxWidth) {
        if (maxWidth <= 0) return;
        float size = fontScale * 1.04F;
        DashUIRenderer.drawHeading(g, uiFont, DashHud.fit(uiFont, value, (int) (maxWidth / size)), x, y, alpha(color), size);
    }
    private void label(GuiGraphics g, String value, int x, int y, int color, int maxWidth) {
        if (maxWidth <= 0) return;
        String fitted = DashHud.fit(uiFont, value, (int) (maxWidth / fontScale));
        var pose = g.pose(); pose.pushMatrix();
        try { pose.translate(x, y).scale(fontScale); DashUIRenderer.drawString(g, uiFont, fitted, 0, 0, alpha(color), false); }
        finally { pose.popMatrix(); }
    }
    private void wrap(GuiGraphics g, String value, int x, int y, int maxWidth, int color, int maxLines) {
        StringBuilder line = new StringBuilder(); int n = 0;
        for (String word : value.split(" ")) {
            if (!line.isEmpty() && textWidth(line + " " + word) > maxWidth) {
                label(g, line.toString(), x, y + n * 13, color, maxWidth);
                if (++n >= maxLines) return;
                line.setLength(0);
            }
            if (!line.isEmpty()) line.append(' ');
            line.append(word);
        }
        if (n < maxLines) label(g, line.toString(), x, y + n * 13, color, maxWidth);
    }
    private void icon(GuiGraphics g, Icon symbol, int x, int y, int size, int color) {
        if (DashUIRenderer.icon(g, symbol, x, y, size, alpha(color))) return;
        var pose = g.pose(); pose.pushMatrix();
        try { pose.translate(x, y).scale(size / 10F); DashDashboardIcons.draw(g, symbol, 0, 0, alpha(color)); }
        finally { pose.popMatrix(); }
    }
    private void fill(GuiGraphics g, int x, int y, int right, int bottom, int color, int radius) {
        int rgb = color & 0xFFFFFF;
        if ((color >>> 24) >= 0xC0 && ((rgb >> 16) & 255) < 80 && ((rgb >> 8) & 255) < 80 && (rgb & 255) < 80)
            color = themed(color, (x + right) * .5F, (y + bottom) * .5F);
        DashShape.fill(g, x, y, right, bottom, radius, alpha(color));
    }
    private void field(GuiGraphics g, int x, int y, int right, int bottom) {
        boolean hover = inside(lastMouseX, lastMouseY, x, y, right, bottom);
        DashShape.frame(g, x, y, right, bottom, 6, alpha(hover ? 0xFF55575C : EDGE), alpha(themed(0xFF111214, (x + right) * .5F, (y + bottom) * .5F)));
        if (right - x > 4 && bottom - y > 4)
            DashShape.frame(g, x + 2, y + 2, right - 2, bottom - 2, 4,
                    alpha(hover ? 0xFF36383D : 0xFF2A2C30), alpha(themed(CONTROL, (x + right) * .5F, (y + bottom) * .5F)));
    }
    private void button(GuiGraphics g, int x, int y, int right, int bottom, String value, Icon symbol, Action action, int data) {
        field(g, x, y, right, bottom);
        if (symbol != null) icon(g, symbol, x + 8, y + (bottom - y - 11) / 2, 11, MUTED);
        label(g, value, x + (symbol == null ? 8 : 26), y + (bottom - y - 9) / 2, TEXT, right - x - (symbol == null ? 16 : 32));
        hit(action, data, x, y, right, bottom);
    }
    private void segment(GuiGraphics g, int x, int y, int right, int bottom, String value, boolean enabled, Action action, int data) {
        fill(g, x, y, right, bottom, enabled ? 0xFF292929 : CONTROL, 5);
        label(g, value, x + 6, y + 7, enabled ? TEXT : MUTED, right - x - 12);
        hit(action, data, x, y, right, bottom);
    }
    private void choiceField(GuiGraphics g, int x, int y, int right, String value, Action action, int data) {
        field(g, x, y, right, y + 22); label(g, value, x + 8, y + 7, TEXT, right - x - 24);
        chevron(g, right - 12, y + 9, false); hit(action, data, x, y, right, y + 22);
    }
    private void colorField(GuiGraphics g, int x, int y, int right, int bottom, int color, Action action, int data) {
        field(g, x, y, right, bottom);
        fill(g, x + 8, y + 6, x + 19, y + 17, color, 5);
        label(g, hex(color), x + 28, y + 7, TEXT, right - x - 34);
        hit(action, data, x, y, right, bottom);
    }
    private void rowTitle(GuiGraphics g, String value, int x, int y) { label(g, value, x, y, TEXT, previewBounds.width - 24); }
    private void slider(GuiGraphics g, int x, int y, int right, float amount, String value, Action action, int data) {
        amount = Mth.clamp(amount, 0, 1);
        int valueWidth = Math.max(36, textWidth(value) + 9), lineRight = right - valueWidth - 6;
        int knob = x + Math.round((lineRight - x) * amount);
        fill(g, x, y + 7, lineRight, y + 9, 0xFF303236, 1);
        fill(g, x, y + 7, knob, y + 9, TEXT, 1);
        fill(g, knob - 3, y + 5, knob + 4, y + 11, TEXT, 3);
        fill(g, knob - 2, y + 6, knob + 3, y + 10, 0xFF171717, 2);
        pill(g, value, right - valueWidth, y + 2);
        hit(action, data, x, y, lineRight, y + 18);
    }
    private void pill(GuiGraphics g, String value, int x, int y) {
        int w = textWidth(value) + 8;
        fill(g, x, y, x + w, y + 15, 0xFF292929, 7);
        label(g, value, x + 4, y + 4, TEXT, w - 8);
    }
    private void drawSwitch(GuiGraphics g, int x, int y, float amount) {
        fill(g, x + 2, y + 1, x + 25, y + 13, ARGB.srgbLerp(amount, 0xFF34363A, 0xFFF1F1F1), 6);
        int knob = x + 4 + Math.round(amount * 11);
        fill(g, knob, y + 3, knob + 8, y + 11, ARGB.srgbLerp(amount, 0xFF85878C, 0xFF101010), 4);
    }
    private void chevron(GuiGraphics g, int x, int y, boolean up) {
        for (int i = 0; i < 3; i++) {
            int dy = up ? 2 - i : i;
            g.fill(x + i, y + dy, x + i + 1, y + dy + 1, alpha(MUTED));
            g.fill(x + 4 - i, y + dy, x + 5 - i, y + dy + 1, alpha(MUTED));
        }
    }
    private void scrollbar(GuiGraphics g, int x, int y, int height, int content, int visible, int offset) {
        if (height < 8 || content <= visible) return;
        int handle = Math.max(12, height * visible / content);
        int top = y + (height - handle) * Mth.clamp(offset, 0, content - visible) / (content - visible);
        fill(g, x, y, x + 2, y + height, 0xFF1A1D22, 1);
        fill(g, x, top, x + 2, top + handle, 0xFF6B707C, 1);
    }
    private void scissor(GuiGraphics g, Rect r) { clip = r; g.enableScissor(r.x, r.y, r.right(), r.bottom()); }
    private void unscissor(GuiGraphics g) { g.disableScissor(); clip = null; }
    private void hit(Action action, int data, int x, int y, int right, int bottom) {
        if (clip != null) { x = Math.max(x, clip.x); y = Math.max(y, clip.y); right = Math.min(right, clip.right()); bottom = Math.min(bottom, clip.bottom()); }
        if (x >= right || y >= bottom || hitCount >= hits.length) return;
        Hit h = hits[hitCount++]; h.action = action; h.data = data; h.x = x; h.y = y; h.right = right; h.bottom = bottom;
    }
    private Rect clampPopup(int x, int y, int width, int height) {
        int w = Math.min(width, panelWidth - contentX - 18), h = Math.min(height, panelHeight - 20);
        return new Rect(Mth.clamp(x, contentX, panelWidth - w - 10), Mth.clamp(y, 10, panelHeight - h - 10), w, h);
    }
    private void popupFrame(GuiGraphics g, Rect r) {
        Dash2DRenderer.glow(g, r.x, r.y, r.width, r.height, 8, 10, alpha(0xAA000000));
        DashShape.frame(g, r.x, r.y, r.right(), r.bottom(), 8, alpha(0xFF434956), alpha(0xFF13161C));
    }
    private void drawTooltip(GuiGraphics g) {
        if (tooltip == null || popup != Popup.NONE || captureKey != null || dragging != null) return;
        int w = Math.min(250, textWidth(tooltip) + 16);
        int x = Mth.clamp(lastMouseX + 12, 8, panelWidth - w - 8), y = Math.min(panelHeight - 39, lastMouseY + 18);
        fill(g, x, y, x + w, y + 32, 0xF52A2E38, 6);
        wrap(g, tooltip, x + 7, y + 6, w - 14, TEXT, 2);
    }
    private int controlAccent() { return DashGuiPreferences.accentControls() ? accent : 0xFFA9ADB6; }
    private int borderAccent() { return DashGuiPreferences.accentBorders() ? accent : 0xFFB3B7C1; }
    private float metricAmount(DashAppearance.Metric metric, Action action) { return dragging == action ? dragAmount : metric.position(); }
    private int alpha(int color) { return Math.round((color >>> 24) * progress * layerOpacity) << 24 | color & 0xFFFFFF; }
    private int textWidth(String value) { return (int) Math.ceil(DashUIRenderer.width(uiFont, value) * fontScale); }
    private double localX(double x) { return (x - panelLeft) / scale; }
    private double localY(double y) { return (y - panelTop - (1 - progress) * 9) / scale; }
    private void notifyStatus(String message) { notice = message; noticeUntil = System.nanoTime() + 3_000_000_000L; }
    private void failed() { notifyStatus(text("Не вдалося застосувати значення", "Не удалось применить значение", "Could not apply this value")); }
    private static float ease(float value) { float v = 1 - value; return 1 - v * v * v; }
    private static String percentage(float value) { return Math.round(value * 100) + "%"; }
    private static String hex(int color) { return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF); }
    private static String format(double value) { return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", ""); }
    private static Component searchLabel() { return Component.literal(text("Пошук модулів", "Поиск модулей", "Search modules")); }
    private static boolean inside(double x, double y, int left, int top, int right, int bottom) { return x >= left && x < right && y >= top && y < bottom; }
    private static Icon moduleIcon(String category) {
        return switch (category) { case "Combat" -> Icon.COMBAT; case "Movement" -> Icon.MOVE; case "Player", "Utility" -> Icon.PLAYER;
            case "Render" -> Icon.RENDER; case "Visual", "Cosmetics" -> Icon.VISUAL; case "FT Helper" -> Icon.PIN;
            default -> Icon.CLIENT; };
    }
    enum Icon { DASH, GRID, COMBAT, MOVE, PLAYER, RENDER, VISUAL, CLIENT, CONFIG, FRIEND, PIN, SLIDERS, SEARCH, STAR, LANGUAGE, PALETTE, FULL, PREVIEW, ELEMENTS, PAUSE }
    private enum Nav {
        ALL("All", "Усе", "Все", Icon.GRID), COMBAT("Combat", "Бій", "Бой", Icon.COMBAT),
        MOVEMENT("Movement", "Рух", "Движение", Icon.MOVE), PLAYER("Player", "Гравець", "Игрок", Icon.PLAYER),
        RENDER("Render", "Рендер", "Рендер", Icon.RENDER), VISUAL("Visual", "Візуал", "Визуал", Icon.VISUAL),
        CLIENT("Client", "Клієнт", "Клиент", Icon.CLIENT), FT_HELPER("FT Helper", "FT Helper", "FT Helper", Icon.PIN),
        CONFIGS("Configs", "Конфіги", "Конфиги", Icon.CONFIG),
        FRIENDS("Friends", "Друзі", "Друзья", Icon.FRIEND), WAYPOINTS("Waypoints", "Мітки", "Метки", Icon.PIN),
        SETTINGS("Settings", "Налаштування", "Настройки", Icon.SLIDERS), SEARCH("Search", "Пошук", "Поиск", Icon.SEARCH);
        final String key, uk, ru; final Icon icon;
        Nav(String key, String uk, String ru, Icon icon) { this.key = key; this.uk = uk; this.ru = ru; this.icon = icon; }
        String label() { return text(uk, ru, key); }
        boolean matches(String value) { return key.equals(value) || this == PLAYER && value.equals("Utility") || this == VISUAL && value.equals("Cosmetics"); }
    }
    private enum Popup { NONE, MODULES, CHOICE, MULTI, TEXT, COLOR, LANGUAGE, LAYOUT, THEME, TOOLS }
    private enum Action { NAVIGATE, PAUSE, GRAPHICS, LAB, SEARCH, FAVORITES, LANGUAGE, THEME, TOOLS, FULLSCREEN, COMPACT_PAGE,
        MODULE_PICKER, SELECT_MODULE, STAR_MODULE, TOGGLE_MODULE, SELECTED_TOGGLE, SELECTED_STAR, CONFIGURE, KEY_CAPTURE,
        SETTING_TOGGLE, SETTING_SLIDER, SETTING_CHOICE, SETTING_MULTI, SETTING_TEXT, SETTING_COLOR,
        ACCENT_COLOR, TINT_COLOR, HUD_ACCENT, COLOR_SWATCH, APPLY_INPUT, CLOSE_POPUP, PREVIEW_LAYOUT, DISPLAY_MODE,
        ACCENT_GROUP, BLUR, GLOW, PANEL_OPACITY, TOGGLE_ELEMENT, EDIT_ELEMENT, RESET_POSITIONS, HUD_EDITOR, APPEARANCE, POPUP_SELECT }
    private static final class ModuleRow {
        final DashClientClient.DashboardModule module; float hover, toggle;
        ModuleRow(DashClientClient.DashboardModule module) { this.module = module; toggle = module.enabled().getAsBoolean() ? 1 : 0; }
    }
    private static final class Hit { Action action; int data, x, y, right, bottom; }
    private record Rect(int x, int y, int width, int height) {
        static final Rect EMPTY = new Rect(0, 0, 0, 0);
        int right() { return x + width; } int bottom() { return y + height; }
        boolean contains(double px, double py) { return inside(px, py, x, y, right(), bottom()); }
    }
}
