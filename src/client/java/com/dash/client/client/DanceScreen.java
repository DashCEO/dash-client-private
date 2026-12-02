package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class DanceScreen extends Screen {
    private final Screen parent;
    private int left, top, panelWidth;

    DanceScreen(Screen parent) {
        super(Component.literal(text("Танці", "Танцы", "Dance")));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.max(180, Math.min(290, width - 16));
        left = (width - panelWidth) / 2;
        top = Math.max(4, (height - 205) / 2);
        int y = top + 34;
        for (Dance.Style style : Dance.Style.values()) {
            addRenderableWidget(DashButton.create(Component.literal(
                    (Dance.style() == style ? "› " : "") + style.label()), button -> {
                        Dance.setStyle(style);
                        rebuildWidgets();
                    }).bounds(left + 12, y, panelWidth - 24, 20).build());
            y += 23;
        }
        int buttonWidth = (panelWidth - 29) / 2;
        addRenderableWidget(DashButton.create(Component.literal(Dance.isEnabled()
                ? text("Зупинити", "Остановить", "Stop") : text("Танцювати", "Танцевать", "Dance")), button -> {
            Dance.toggle();
            if (Dance.isEnabled()) minecraft.setScreen(null);
            else rebuildWidgets();
        }).bounds(left + 12, top + 168, buttonWidth, 20).build());
        addRenderableWidget(DashButton.create(Component.literal(text("Назад", "Назад", "Back")),
                button -> onClose()).bounds(left + 17 + buttonWidth, top + 168, buttonWidth, 20).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xA0090D18);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        DashShape.frame(graphics, left, top, left + panelWidth, top + 202, 9, 0x70567BC9, 0xF0101522);
        var uiFont = DashTypography.font(font);
        DashUIRenderer.drawString(graphics, uiFont, title, left + 12, top + 12, 0xFFF0F4FF, false);
        DashUIRenderer.drawString(graphics, uiFont,
                text("F5 · вигляд від третьої особи", "F5 · вид от третьего лица", "F5 · third-person view"),
                left + 12, top + 151, 0xFFA6B4D4, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
}
