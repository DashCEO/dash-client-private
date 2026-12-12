package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.DashModuleSettings.Control;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class AimAssistScreen extends Screen {
    private enum Page { TARGET, FREE, LEGIT }
    private final Screen parent;
    private final AimAssist aim;
    private Page page = Page.TARGET;
    private int firstRow;
    private int left, top, panelWidth, panelHeight, visibleRows;
    private List<Row> rows = List.of();

    AimAssistScreen(Screen parent, AimAssist aim) {
        super(Component.literal("Aim Assist"));
        this.parent = parent;
        this.aim = aim;
    }

    @Override protected void init() {
        panelWidth = Math.min(390, width - 12);
        panelHeight = Math.min(270, height - 12);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        if (panelWidth < 120 || panelHeight < 100) return;
        int tabWidth = (panelWidth - 32) / 3;
        for (Page choice : Page.values()) {
            String label = switch (choice) {
                case TARGET -> text("Ціль", "Цель", "Target");
                case FREE -> "Free";
                case LEGIT -> "Legit";
            };
            var button = Button.builder(Component.literal(label), pressed -> {
                page = choice;
                firstRow = 0;
                rebuildWidgets();
            }).bounds(left + 12 + choice.ordinal() * (tabWidth + 4), top + 29, tabWidth, 20).build();
            button.active = page != choice;
            addRenderableWidget(button);
        }
        var expanded = new ArrayList<Row>();
        for (Control control : DashModuleSettings.aimControls()) {
            boolean free = control.id().startsWith("aim.free.");
            boolean legit = control.id().startsWith("aim.legit.");
            boolean included = switch (page) {
                case TARGET -> !free && !legit;
                case FREE -> free;
                case LEGIT -> legit;
            };
            if (!included) continue;
            if (control.kind() == DashModuleSettings.Kind.MULTISELECT) {
                for (int option = 0; option < control.options().size(); option++) expanded.add(new Row(control, option));
            } else expanded.add(new Row(control, -1));
        }
        rows = List.copyOf(expanded);
        visibleRows = Math.max(1, (panelHeight - 88) / 23);
        firstRow = Math.clamp(firstRow, 0, Math.max(0, rows.size() - visibleRows));
        for (int i = firstRow; i < Math.min(rows.size(), firstRow + visibleRows); i++) {
            Row row = rows.get(i);
            int y = top + 57 + (i - firstRow) * 23;
            Control control = row.control();
            if (control.kind() == DashModuleSettings.Kind.SLIDER) {
                addRenderableWidget(new Slider(left + 12, y, panelWidth - 24, control));
            } else {
                var button = Button.builder(Component.literal(row.label()), pressed -> {
                    if (row.option() >= 0) control.setValue(control.selectionMask() ^ (1 << row.option()));
                    else if (control.kind() == DashModuleSettings.Kind.TOGGLE) control.setValue(!control.bool());
                    else if (control.kind() == DashModuleSettings.Kind.CHOICE)
                        control.setValue((control.index() + 1) % control.options().size());
                    pressed.setMessage(Component.literal(row.label()));
                }).bounds(left + 12, y, panelWidth - 24, 20).build();
                addRenderableWidget(button);
            }
        }
        int footer = top + panelHeight - 25;
        if (rows.size() > visibleRows) {
            var up = Button.builder(Component.literal("↑"), b -> scroll(-1)).bounds(left + 12, footer, 26, 20).build();
            up.active = firstRow > 0;
            addRenderableWidget(up);
            var down = Button.builder(Component.literal("↓"), b -> scroll(1)).bounds(left + 42, footer, 26, 20).build();
            down.active = firstRow + visibleRows < rows.size();
            addRenderableWidget(down);
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(left + 74, footer, panelWidth - 86, 20).build());
    }

    private void scroll(int direction) {
        firstRow = Math.clamp(firstRow + direction, 0, Math.max(0, rows.size() - visibleRows));
        rebuildWidgets();
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (x >= left && x <= left + panelWidth && y >= top && y <= top + panelHeight && vertical != 0) {
            scroll(vertical > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        graphics.fill(0, 0, width, height, 0xA2080810);
        DashShape.frame(graphics, left, top, left + panelWidth, top + panelHeight, 9,
                HudSettings.shade(.26F), HudSettings.shade(.055F));
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        renderBackground(graphics, mouseX, mouseY, partial);
        DashUIRenderer.drawString(graphics, DashTypography.font(font), "Aim Assist · " + aim.options().rotation().name(),
                left + 12, top + 11, 0xFFF2EEFF, false);
        super.render(graphics, mouseX, mouseY, partial);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }

    private record Row(Control control, int option) {
        String label() {
            if (option >= 0) {
                boolean enabled = (control.selectionMask() & (1 << option)) != 0;
                return control.label() + " · " + control.options().get(option) + (enabled ? " ✓" : " ×");
            }
            return switch (control.kind()) {
                case TOGGLE -> control.label() + (control.bool() ? " ✓" : " ×");
                case CHOICE -> control.label() + " · " + control.options().get(control.index());
                default -> control.label();
            };
        }
    }

    private final class Slider extends AbstractSliderButton {
        private final Control control;

        Slider(int x, int y, int width, Control control) {
            super(x, y, width, 20, Component.empty(),
                    (control.number() - control.min()) / (control.max() - control.min()));
            this.control = control;
            updateMessage();
        }

        @Override protected void updateMessage() {
            if (control == null) return;
            String format = control.step() >= 1 ? "%.0f" : control.step() >= .1 ? "%.1f" : "%.2f";
            setMessage(Component.literal(control.label() + " · " + String.format(Locale.ROOT, format, control.number())));
        }

        @Override protected void applyValue() {
            control.setValue(control.min() + value * (control.max() - control.min()));
            value = (control.number() - control.min()) / (control.max() - control.min());
        }
    }
}