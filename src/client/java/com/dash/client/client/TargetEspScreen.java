package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashModuleSettings.Control;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class TargetEspScreen extends Screen {
    private static final int PADDING = 11;
    private static final int GAP = 5;
    private static final int ROW_HEIGHT = 24;
    private static final int CONTENT_TOP = 54;
    private static final int TEXT_COLOR = 0xFFF2EEFF;
    private static final int MUTED_COLOR = 0xFFCFC6DC;
    private static final int INVALID_COLOR = 0xFFFF9B9B;
    private static final List<String> APPEARANCE = List.of("target.size", "target.opacity", "target.radius",
            "target.thickness", "target.glow", "target.color");
    private static final List<String> ANIMATION = List.of("target.speed", "target.hold", "target.density", "target.tail");

    private enum Page { STYLE, APPEARANCE, ANIMATION }

    private final Screen parent;
    private List<Control> controls;
    private Page page = Page.STYLE;
    private Font uiFont;
    private EditBox colorField;
    private Control colorControl;
    private int left, top, panelWidth, panelHeight, contentWidth, columns, firstRow, visibleRows, rowCount;

    TargetEspScreen(Screen parent) {
        super(Component.literal("Target ESP"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        controls = DashModuleSettings.targetEspControls();
        uiFont = DashTypography.font(font);
        colorField = null;
        colorControl = null;
        panelWidth = Math.min(345, width - 8);
        panelHeight = Math.min(211, height - 8);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        contentWidth = panelWidth - PADDING * 2;
        if (contentWidth < 40 || panelHeight < 55) return;

        int tabWidth = (contentWidth - 2 * GAP) / 3;
        for (var tab : Page.values()) {
            int x = left + PADDING + tab.ordinal() * (tabWidth + GAP);
            button(x, top + 28, tabWidth, pageLabel(tab), page != tab, () -> {
                page = tab;
                firstRow = 0;
                refresh();
            });
        }

        columns = page == Page.STYLE ? (contentWidth >= 230 ? 3 : 2) : (contentWidth >= 250 ? 2 : 1);
        var style = control("target.style");
        rowCount = switch (page) {
            case STYLE -> rowsFor(style.options().size()) + 1;
            case APPEARANCE -> rowsFor(APPEARANCE.size());
            case ANIMATION -> rowsFor(ANIMATION.size());
        };
        visibleRows = Math.max(0, (panelHeight - CONTENT_TOP - 27) / ROW_HEIGHT);
        firstRow = Math.clamp(firstRow, 0, maxScroll());
        if (page == Page.STYLE) addStyleControls(style, control("target.trigger"));
        else addSettings(page == Page.APPEARANCE ? APPEARANCE : ANIMATION);

        int footer = top + panelHeight - 24;
        if (maxScroll() > 0 && visibleRows > 0) {
            button(left + PADDING, footer, 20, "↑", firstRow > 0, () -> scroll(-1));
            button(left + PADDING + 24, footer, 20, "↓", firstRow < maxScroll(), () -> scroll(1));
            button(left + PADDING + 49, footer, contentWidth - 49,
                    Component.translatable("gui.done").getString(), true, this::onClose);
        } else {
            button(left + PADDING, footer, contentWidth, Component.translatable("gui.done").getString(), true, this::onClose);
        }
    }

    private void addStyleControls(Control style, Control trigger) {
        Button[] styleButtons = new Button[style.options().size()];
        int w = (contentWidth - (columns - 1) * GAP) / columns;
        for (int i = 0; i < styleButtons.length; i++) {
            int row = i / columns;
            if (!isVisible(row)) continue;
            int selected = i;
            styleButtons[i] = button(left + PADDING + (i % columns) * (w + GAP), rowY(row), w,
                    style.options().get(i), style.index() != i, () -> {
                        if (!style.setValue(selected)) return;
                        for (int j = 0; j < styleButtons.length; j++) {
                            if (styleButtons[j] != null) styleButtons[j].active = j != selected;
                        }
                    });
        }
        int row = rowsFor(style.options().size());
        if (isVisible(row)) {
            button(left + PADDING, rowY(row), contentWidth, choiceLabel(trigger), true, () -> {
                if (trigger.setValue((trigger.index() + 1) % trigger.options().size())) refresh();
            });
        }
    }

    private void addSettings(List<String> ids) {
        int w = (contentWidth - (columns - 1) * GAP) / columns;
        for (int i = 0; i < ids.size(); i++) {
            int row = i / columns;
            if (!isVisible(row)) continue;
            var setting = control(ids.get(i));
            int x = left + PADDING + (i % columns) * (w + GAP);
            if (setting.kind() == DashModuleSettings.Kind.COLOR) addColorField(x, rowY(row), w, setting);
            else addRenderableWidget(new SettingSlider(x, rowY(row), w, setting));
        }
    }

    private void addColorField(int x, int y, int w, Control setting) {
        colorControl = setting;
        var label = Component.literal(setting.label());
        colorField = addRenderableWidget(new EditBox(uiFont, x + 23, y + 1, w - 23, 18, label));
        colorField.setTooltip(Tooltip.create(label));
        colorField.setMaxLength(7);
        colorField.setValue(String.format(Locale.ROOT, "#%06X", setting.color() & 0xFFFFFF));
        colorField.setResponder(value -> {
            String rgb = value.startsWith("#") ? value.substring(1) : value;
            boolean applied = rgb.matches("[0-9a-fA-F]{6}") && setting.setValue(Integer.parseInt(rgb, 16));
            colorField.setTextColor(applied ? TEXT_COLOR : INVALID_COLOR);
        });
    }

    private Control control(String id) {
        return controls.stream().filter(control -> control.id().equals(id)).findFirst().orElseThrow();
    }

    private Button button(int x, int y, int w, String label, boolean active, Runnable action) {
        var button = addRenderableWidget(DashButton.create(Component.literal(label), b -> action.run())
                .bounds(x, y, w, 20).build());
        button.active = active;
        return button;
    }

    private static String pageLabel(Page page) {
        return switch (page) {
            case STYLE -> text("Стиль", "Стиль", "Style");
            case APPEARANCE -> text("Вигляд", "Вид", "Appearance");
            case ANIMATION -> text("Анімація", "Анимация", "Animation");
        };
    }

    private static String choiceLabel(Control setting) {
        return setting.label() + " · " + setting.options().get(setting.index());
    }

    private int rowsFor(int count) { return (count + columns - 1) / columns; }
    private int maxScroll() { return Math.max(0, rowCount - visibleRows); }
    private int rowY(int row) { return top + CONTENT_TOP + (row - firstRow) * ROW_HEIGHT; }
    private boolean isVisible(int row) { return row >= firstRow && row < firstRow + visibleRows; }

    private void refresh() {
        setFocused(null);
        clearWidgets();
        init();
    }

    private void scroll(int direction) {
        int next = Math.clamp(firstRow + direction, 0, maxScroll());
        if (next == firstRow) return;
        firstRow = next;
        refresh();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (visibleRows > 0 && maxScroll() > 0 && vertical != 0
                && mouseX >= left && mouseX < left + panelWidth
                && mouseY >= top + CONTENT_TOP && mouseY < top + panelHeight - 24) {
            scroll(vertical > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xA2080810);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 9,
                HudSettings.shade(.26F), HudSettings.shade(.055F));
        DashShape.fill(graphics, left + 11, top + 6, left + Math.min(48, panelWidth - 11), top + 8, 1, HudSettings.accent());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        if (contentWidth < 40 || panelHeight < 55) return;
        DashUIRenderer.drawString(graphics, uiFont, title.getString(), left + PADDING, top + 14, TEXT_COLOR, false);
        String label = TargetEsp.settings().style().label();
        int labelWidth = DashUIRenderer.width(uiFont, label);
        if (labelWidth < contentWidth / 2) {
            DashUIRenderer.drawString(graphics, uiFont, label, left + panelWidth - PADDING - labelWidth,
                    top + 14, MUTED_COLOR, false);
        }
        if (colorField != null) {
            int x = colorField.getX() - 23;
            int y = colorField.getY();
            DashShape.frame(graphics, x, y, x + 18, y + 18, 4, HudSettings.shade(.26F), colorControl.color());
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }

    private final class SettingSlider extends AbstractSliderButton {
        private final Control control;

        SettingSlider(int x, int y, int w, Control control) {
            super(x, y, w, 20, Component.empty(), (control.number() - control.min()) / (control.max() - control.min()));
            this.control = control;
            setTooltip(Tooltip.create(Component.literal(control.label())));
            updateMessage();
        }

        @Override protected void updateMessage() {
            double current = control.number();
            String format = control.step() >= 1 ? "%.0f" : control.step() >= .1 ? "%.1f" : "%.2f";
            String valueLabel = String.format(Locale.ROOT, format, current);
            setMessage(Component.literal(DashHud.fit(uiFont, control.label() + " · " + valueLabel, getWidth() - 8)));
        }

        @Override protected void applyValue() {
            control.setValue(control.min() + value * (control.max() - control.min()));
            value = (control.number() - control.min()) / (control.max() - control.min());
        }
    }
}
