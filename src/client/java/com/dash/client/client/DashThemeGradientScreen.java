package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.awt.Color;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

/** Editor for the existing Dash appearance. All controls update the live appearance directly. */
final class DashThemeGradientScreen extends Screen {
    private static final int TEXT = 0xFFF3F3F5, MUTED = 0xFFA2A2A8, EDGE = 0xFF35373C;
    private static final DashAppearance.ColorPreset[] COLORS = DashAppearance.ColorPreset.values();
    private static final DashAppearance.GradientPreset[] GRADIENTS = DashAppearance.GradientPreset.values();
    private static final DashAppearance.GradientDirection[] DIRECTIONS = DashAppearance.GradientDirection.values();
    private final Screen parent;
    private Font uiFont;
    private boolean gradientPage;
    private int editorScroll;
    private int left, top, panelWidth, panelHeight, editorWidth, previewX, previewWidth;
    private String status = "";

    DashThemeGradientScreen(Screen parent) {
        super(Component.literal(text("Теми і градієнти", "Темы и градиенты", "Themes & gradients")));
        this.parent = parent;
    }

    @Override protected void init() {
        uiFont = DashTypography.font(font);
        panelWidth = Math.max(1, Math.min(460, width - 12));
        panelHeight = Math.max(1, Math.min(230, height - 12));
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        previewWidth = Math.max(70, Math.min(136, panelWidth / 3));
        editorWidth = panelWidth - previewWidth - 32;
        previewX = left + 20 + editorWidth;
        int x = left + 10, y = top + 29;
        int half = (editorWidth - 5) / 2;
        button(x, y, half, 17, text("Колір", "Цвет", "Color"), !gradientPage,
                () -> show(false));
        button(x + half + 5, y, editorWidth - half - 5, 17,
                text("Градієнт", "Градиент", "Gradient"), gradientPage, () -> show(true));
        editorScroll = Mth.clamp(editorScroll, 0, maxEditorScroll());
        int editorStart = children().size();
        if (gradientPage) buildGradient(x, top + 54 - editorScroll);
        else buildColors(x, top + 54 - editorScroll);
        for (int i = editorStart; i < children().size(); i++) {
            if (children().get(i) instanceof AbstractWidget widget) {
                widget.visible = widget.getY() >= top + 50 && widget.getBottom() <= top + panelHeight - 29;
            }
        }
        button(x, top + panelHeight - 24, editorWidth, 17,
                text("Готово", "Готово", "Done"), false, this::onClose);
    }

    private void buildColors(int x, int y) {
        int cols = 5, gap = 4, cell = (editorWidth - gap * (cols - 1)) / cols;
        for (int i = 0; i < COLORS.length; i++) {
            var preset = COLORS[i];
            int px = x + (i % cols) * (cell + gap), py = y + (i / cols) * 26;
            int color = preset == DashAppearance.ColorPreset.CUSTOM ? DashAppearance.colorFirst() : preset.color;
            addRenderableWidget(new ColorPresetButton(px, py, cell, 22, preset.label, color,
                    preset == DashAppearance.colorPreset(), () -> {
                        if (preset == DashAppearance.ColorPreset.CUSTOM) {
                            DashAppearance.setGradientEnabled(false); openPicker(true);
                        }
                        else { DashAppearance.selectColorPreset(preset); DashAppearance.save(); refresh(); }
                    }));
        }
        int yy = y + 58;
        addRenderableWidget(new ThemeSlider(x, yy, editorWidth, 19, false));
        button(x, yy + 25, editorWidth, 18, text("Власний колір…", "Свой цвет…", "Custom color…"), false,
                () -> { DashAppearance.setGradientEnabled(false); openPicker(true); });
        button(x, yy + 49, editorWidth, 18,
                DashAppearance.gradientEnabled() ? text("Градієнт: увімкнено", "Градиент: включён", "Gradient: on")
                        : text("Градієнт: вимкнено", "Градиент: выключен", "Gradient: off"),
                DashAppearance.gradientEnabled(), () -> {
                    DashAppearance.setGradientEnabled(!DashAppearance.gradientEnabled()); DashAppearance.save(); refresh();
                });
    }

    private void buildGradient(int x, int y) {
        int gap = 4, w = (editorWidth - gap * 3) / 4;
        for (int i = 0; i < GRADIENTS.length; i++) {
            var preset = GRADIENTS[i];
            int px = x + (i % 4) * (w + gap), py = y + (i / 4) * 23;
            addRenderableWidget(new GradientPresetButton(px, py, w, 19, preset.label, preset.first, preset.second,
                    () -> { DashAppearance.selectGradientPreset(preset); DashAppearance.save(); refresh(); }));
        }
        button(x + 3 * (w + gap), y + 23, w, 19,
                DashAppearance.gradientEnabled() ? text("Увімк.", "Вкл.", "On") : text("Вимк.", "Выкл.", "Off"),
                DashAppearance.gradientEnabled(), () -> {
                    DashAppearance.setGradientEnabled(!DashAppearance.gradientEnabled()); DashAppearance.save(); refresh();
                });
        int half = (editorWidth - 5) / 2, yy = y + 49;
        addRenderableWidget(new ColorPresetButton(x, yy, half, 19,
                text("Колір 1", "Цвет 1", "Color 1"), DashAppearance.colorFirst(), false, () -> openPicker(true)));
        addRenderableWidget(new ColorPresetButton(x + half + 5, yy, editorWidth - half - 5, 19,
                text("Колір 2", "Цвет 2", "Color 2"), DashAppearance.colorSecond(), false, () -> openPicker(false)));
        yy += 24;
        button(x, yy, half, 18, text("Поміняти", "Поменять", "Swap"), false,
                () -> { DashAppearance.swapGradient(); DashAppearance.save(); refresh(); });
        button(x + half + 5, yy, editorWidth - half - 5, 18, directionLabel(), false, () -> {
            DashAppearance.setDirection(DIRECTIONS[(DashAppearance.direction().ordinal() + 1) % DIRECTIONS.length]);
            DashAppearance.save(); refresh();
        });
        addRenderableWidget(new ThemeSlider(x, yy + 23, editorWidth, 18, false));
        addRenderableWidget(new ThemeSlider(x, yy + 45, editorWidth, 18, true));
    }

    private String directionLabel() {
        return switch (DashAppearance.direction()) {
            case HORIZONTAL -> text("Горизонтально", "Горизонтально", "Horizontal");
            case VERTICAL -> text("Вертикально", "Вертикально", "Vertical");
            case DIAGONAL -> text("Діагонально", "Диагонально", "Diagonal");
            case RADIAL -> text("Радіально", "Радиально", "Radial");
        };
    }

    private int maxEditorScroll() { return Math.max(0, 190 - (panelHeight - 29)); }
    private void show(boolean gradient) { if (gradientPage != gradient) { gradientPage = gradient; editorScroll = 0; refresh(); } }
    private void refresh() { clearWidgets(); init(); }
    private void openPicker(boolean first) { minecraft.setScreen(new ColorPicker(this, first)); }
    private void button(int x, int y, int w, int h, String label, boolean selected, Runnable action) {
        addRenderableWidget(new Tile(x, y, w, h, label, selected, action));
    }
    @Override public void renderBackground(GuiGraphics g, int x, int y, float delta) {
        g.fill(0, 0, width, height, 0xA308090B);
    }
    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderBackground(g, mouseX, mouseY, delta);
        DashAppearance.drawPanel(g, left, top, left + panelWidth, top + panelHeight,
                DashAppearance.menuBackground(), false);
        DashUIRenderer.drawHeading(g, uiFont, title.getString(), left + 10, top + 11, TEXT, 1);
        drawPreview(g);
        if (maxEditorScroll() > 0) {
            String hint = text("Прокрутіть налаштування", "Прокрутите настройки", "Scroll settings");
            DashUIRenderer.drawString(g, uiFont, DashHud.fit(uiFont, hint, editorWidth), left + 10, top + panelHeight - 35, MUTED, false);
        }
        if (!status.isEmpty()) DashUIRenderer.drawString(g, uiFont, status, left + 10, top + panelHeight - 35, MUTED, false);
        super.render(g, mouseX, mouseY, delta);
    }
    private void drawPreview(GuiGraphics g) {
        int x = previewX, y = top + 29, w = previewWidth, h = Math.max(24, panelHeight - 53);
        DashShape.frame(g, x, y, x + w, y + h, 7, EDGE, 0xFF101114);
        DashUIRenderer.drawHeading(g, uiFont, text("Прев'ю", "Превью", "Preview"), x + 8, y + 8, TEXT, .95F);
        int sampleY = y + 23, sampleH = Math.max(30, h - 34);
        int a = DashAppearance.tintAt(.20F, .20F), b = DashAppearance.tintAt(.80F, .60F);
        float amount = DashAppearance.themeAmountAt(.5F, .5F);
        int back = blend(0xFF131416, a, amount), panel = blend(0xFF24262A, b, amount);
        DashShape.fill(g, x + 7, sampleY, x + w - 7, sampleY + sampleH, 5, back);
        DashShape.frame(g, x + 13, sampleY + 8, x + w - 13, sampleY + Math.min(sampleH - 8, 66), 5, EDGE, panel);
        int controlY = sampleY + 27;
        DashShape.frame(g, x + 19, controlY, x + w - 19, controlY + 16, 4, EDGE, blend(0xFF33353A, a, amount));
        DashUIRenderer.drawString(g, uiFont, text("Кнопка", "Кнопка", "Button"), x + 23, controlY + 4, TEXT, false);
        DashShape.fill(g, x + 19, controlY + 23, x + 40, controlY + 33, 5, a);
        DashShape.fill(g, x + 30, controlY + 25, x + 38, controlY + 31, 3, 0xFFFFFFFF);
        DashUIRenderer.drawString(g, uiFont, "Accent", x + 44, controlY + 24, MUTED, false);
        int barY = sampleY + sampleH - 17;
        if (barY > controlY + 34) {
            int barX = x + 13, barW = w - 26;
            for (int row = 0; row < 4; row++) for (int col = 0; col < 20; col++) {
                int x0 = barX + col * barW / 20, x1 = barX + (col + 1) * barW / 20;
                int y0 = barY + row * 10 / 4, y1 = barY + (row + 1) * 10 / 4;
                g.fill(x0, y0, x1, y1, DashAppearance.tintAt((col + .5F) / 20F, (row + .5F) / 4F));
            }
        }
    }
    private static int blend(int base, int tint, float amount) { return ARGB.srgbLerp(Mth.clamp(amount, 0, .30F), base, tint | 0xFF000000); }
    private static void drawGradient(GuiGraphics g, int x, int y, int w, int h, int a, int b) {
        Dash2DRenderer.gradient(g, x, y, w, h, 3, a, b, b, a);
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (maxEditorScroll() > 0 && x >= left + 10 && x < left + 10 + editorWidth
                && y >= top + 49 && y < top + panelHeight - 28 && vertical != 0) {
            editorScroll = Mth.clamp(editorScroll + (vertical > 0 ? -20 : 20), 0, maxEditorScroll());
            refresh(); return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }
    @Override public void onClose() { DashAppearance.save(); minecraft.setScreen(parent); }

    private class Tile extends Button {
        final boolean selected;
        Tile(int x, int y, int w, int h, String label, boolean selected, Runnable action) {
            super(x, y, w, h, Component.literal(label), button -> action.run(), DEFAULT_NARRATION);
            this.selected = selected;
        }
        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int edge = isHoveredOrFocused() || selected ? DashAppearance.menuAccent() : EDGE;
            DashShape.frame(g, getX(), getY(), getRight(), getBottom(), 4, edge, selected ? 0xFF292C32 : 0xFF1B1D21);
            drawLabel(g, getMessage().getString(), getX() + 4, getY() + (getHeight() - 8) / 2, getWidth() - 8, TEXT);
        }
    }
    private final class ColorPresetButton extends Tile {
        final int color;
        ColorPresetButton(int x, int y, int w, int h, String label, int color, boolean selected, Runnable action) {
            super(x, y, w, h, label, selected, action); this.color = color;
            setTooltip(Tooltip.create(Component.literal(label)));
        }
        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int edge = isHoveredOrFocused() || selected ? color : EDGE;
            DashShape.frame(g, getX(), getY(), getRight(), getBottom(), 4, edge, 0xFF1B1D21);
            DashShape.fill(g, getX() + 4, getY() + (getHeight() - 8) / 2, getX() + 12, getY() + (getHeight() + 8) / 2, 4, color);
            drawLabel(g, getMessage().getString(), getX() + 15, getY() + (getHeight() - 8) / 2, getWidth() - 18, TEXT);
        }
    }
    private final class GradientPresetButton extends Tile {
        final int first, second;
        GradientPresetButton(int x, int y, int w, int h, String label, int first, int second, Runnable action) {
            super(x, y, w, h, label, false, action); this.first = first; this.second = second;
            setTooltip(Tooltip.create(Component.literal(label)));
        }
        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            DashShape.frame(g, getX(), getY(), getRight(), getBottom(), 4, isHoveredOrFocused() ? first : EDGE, 0xFF1B1D21);
            drawGradient(g, getX() + 3, getY() + 3, Math.max(1, getWidth() - 6), 4, first, second);
            drawLabel(g, getMessage().getString(), getX() + 3, getY() + 9, getWidth() - 6, TEXT);
        }
    }
    private void drawLabel(GuiGraphics g, String value, int x, int y, int width, int color) {
        if (width > 0) DashUIRenderer.drawString(g, uiFont, DashHud.fit(uiFont, value, width), x, y, color, false);
    }
    private final class ThemeSlider extends AbstractSliderButton {
        final boolean gradient;
        ThemeSlider(int x, int y, int w, int h, boolean gradient) {
            super(x, y, w, h, Component.empty(), gradient ? DashAppearance.gradientIntensity() : DashAppearance.themeIntensity() / .30F);
            this.gradient = gradient; updateMessage();
        }
        @Override protected void updateMessage() {
            if (gradient) setMessage(Component.literal(text("Сила градієнта", "Сила градиента", "Gradient strength") + " · " + Math.round(value * 100) + "%"));
            else setMessage(Component.literal(text("Відтінок теми", "Оттенок темы", "Theme tint") + " · " + Math.round(value * 30) + "%"));
        }
        @Override protected void applyValue() {
            if (gradient) DashAppearance.setGradientIntensity((float) value);
            else DashAppearance.setThemeIntensity((float) value * .30F);
        }
        @Override public void onRelease(MouseButtonEvent event) { super.onRelease(event); DashAppearance.save(); }
        @Override public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int x = getX(), y = getY(), right = getRight(), bottom = getBottom();
            DashShape.frame(g, x, y, right, bottom, 4, isHoveredOrFocused() ? DashAppearance.menuAccent() : EDGE, 0xFF1B1D21);
            drawLabel(g, getMessage().getString(), x + 5, y + 2, getWidth() - 10, TEXT);
            int end = right - 5, start = x + 5, knob = start + (int) Math.round((end - start) * value);
            g.fill(start, bottom - 4, end, bottom - 3, 0xFF52545A);
            g.fill(start, bottom - 4, knob, bottom - 3, DashAppearance.menuAccent());
        }
    }

    /** Live HSB picker with direct six-digit HEX entry; no external library or network needed. */
    private static final class ColorPicker extends Screen {
        private final DashThemeGradientScreen parent;
        private final boolean first;
        private float hue, saturation, brightness;
        private int left, top, panelWidth, panelHeight, squareX, squareY, squareSize, hueX;
        private boolean draggingSquare, draggingHue, updating;
        private EditBox hex;
        private String error = "";
        ColorPicker(DashThemeGradientScreen parent, boolean first) {
            super(Component.literal(text("Вибір кольору", "Выбор цвета", "Choose color")));
            this.parent = parent; this.first = first;
            int c = first ? DashAppearance.colorFirst() : DashAppearance.colorSecond();
            float[] hsb = Color.RGBtoHSB(c >> 16 & 255, c >> 8 & 255, c & 255, null);
            hue = hsb[0]; saturation = hsb[1]; brightness = hsb[2];
        }
        @Override protected void init() {
            panelWidth = Math.max(1, Math.min(260, width - 12));
            panelHeight = Math.max(1, Math.min(210, height - 12));
            left = (width - panelWidth) / 2; top = (height - panelHeight) / 2;
            squareX = left + 12; squareY = top + 29;
            squareSize = Math.max(12, Math.min(126, Math.min(panelHeight - 74, panelWidth - 72)));
            hueX = squareX + squareSize + 10;
            hex = addRenderableWidget(new EditBox(DashTypography.font(font), left + 12, top + panelHeight - 39,
                    panelWidth - 104, 16, Component.literal("HEX")));
            hex.setMaxLength(7); hex.setValue(String.format("%06X", color() & 0xFFFFFF));
            hex.setResponder(value -> {
                if (updating) return;
                String raw = value.strip().replace("#", "");
                if (!raw.matches("[0-9a-fA-F]{6}")) { error = text("6 HEX цифр", "6 HEX цифр", "6 hex digits"); return; }
                int c = 0xFF000000 | Integer.parseInt(raw, 16);
                float[] hsb = Color.RGBtoHSB(c >> 16 & 255, c >> 8 & 255, c & 255, null);
                hue = hsb[0]; saturation = hsb[1]; brightness = hsb[2]; error = ""; apply(c);
            });
            addRenderableWidget(DashButton.create(Component.literal(text("Готово", "Готово", "Done")), b -> onClose())
                    .bounds(left + panelWidth - 84, top + panelHeight - 39, 72, 16).build());
        }
        private int color() { return Color.HSBtoRGB(hue, saturation, brightness); }
        private void apply(int c) {
            if (first) DashAppearance.setColorFirst(c); else DashAppearance.setColorSecond(c);
        }
        private void sync() {
            int c = color(); apply(c); updating = true;
            try { hex.setValue(String.format("%06X", c & 0xFFFFFF)); } finally { updating = false; }
            error = "";
        }
        @Override public void renderBackground(GuiGraphics g, int x, int y, float delta) { g.fill(0, 0, width, height, 0xB0090A0D); }
        @Override public void render(GuiGraphics g, int mx, int my, float delta) {
            renderBackground(g, mx, my, delta);
            DashAppearance.drawPanel(g, left, top, left + panelWidth, top + panelHeight, DashAppearance.menuBackground(), false);
            Font f = DashTypography.font(font);
            DashUIRenderer.drawHeading(g, f, title.getString(), left + 12, top + 11, TEXT, 1);
            int n = 24;
            for (int sy = 0; sy < n; sy++) for (int sx = 0; sx < n; sx++) {
                int x0 = squareX + sx * squareSize / n, x1 = squareX + (sx + 1) * squareSize / n;
                int y0 = squareY + sy * squareSize / n, y1 = squareY + (sy + 1) * squareSize / n;
                g.fill(x0, y0, x1, y1, Color.HSBtoRGB(hue, (sx + .5F) / n, 1 - (sy + .5F) / n));
            }
            for (int i = 0; i < n; i++) g.fill(hueX, squareY + i * squareSize / n, hueX + 12,
                    squareY + (i + 1) * squareSize / n, Color.HSBtoRGB(i / (float) n, 1, 1));
            int px = squareX + Math.round(saturation * (squareSize - 1));
            int py = squareY + Math.round((1 - brightness) * (squareSize - 1));
            DashShape.frame(g, px - 3, py - 3, px + 4, py + 4, 3, 0xFFFFFFFF, 0x00000000);
            int hy = squareY + Math.round(hue * (squareSize - 1));
            g.fill(hueX - 2, hy, hueX + 14, hy + 1, 0xFFFFFFFF);
            DashShape.frame(g, hueX + 20, squareY, left + panelWidth - 12, squareY + 26, 4, EDGE, color());
            if (!error.isEmpty()) DashUIRenderer.drawString(g, f, error, left + 12, top + panelHeight - 51, 0xFFFF9B9B, false);
            super.render(g, mx, my, delta);
        }
        private void adjust(double x, double y) {
            if (draggingSquare) { saturation = Mth.clamp((float) (x - squareX) / (squareSize - 1), 0, 1); brightness = 1 - Mth.clamp((float) (y - squareY) / (squareSize - 1), 0, 1); }
            if (draggingHue) hue = Mth.clamp((float) (y - squareY) / (squareSize - 1), 0, 1);
            sync();
        }
        @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (event.button() == 0 && event.y() >= squareY && event.y() < squareY + squareSize) {
                draggingSquare = event.x() >= squareX && event.x() < squareX + squareSize;
                draggingHue = event.x() >= hueX - 2 && event.x() < hueX + 14;
                if (draggingSquare || draggingHue) { adjust(event.x(), event.y()); return true; }
            }
            return super.mouseClicked(event, doubleClick);
        }
        @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
            if (draggingSquare || draggingHue) { adjust(event.x(), event.y()); return true; }
            return super.mouseDragged(event, dx, dy);
        }
        @Override public boolean mouseReleased(MouseButtonEvent event) {
            if (draggingSquare || draggingHue) { draggingSquare = draggingHue = false; DashAppearance.save(); return true; }
            return super.mouseReleased(event);
        }
        @Override public boolean keyPressed(KeyEvent event) {
            if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
                if (error.isEmpty()) onClose(); return true;
            }
            return super.keyPressed(event);
        }
        @Override public boolean isPauseScreen() { return false; }
        @Override public void onClose() { DashAppearance.save(); minecraft.setScreen(parent); }
    }
}
