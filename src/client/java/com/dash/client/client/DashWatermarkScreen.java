package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class DashWatermarkScreen extends Screen {
    private final Screen parent;
    private int left;
    private int top;
    private int panelWidth;

    DashWatermarkScreen(Screen parent) {
        super(Component.literal("Watermark"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.max(1, Math.min(270, width - 16));
        left = (width - panelWidth) / 2;
        top = Math.max(4, (height - 174) / 2);
        int column = (panelWidth - 25) / 2;
        addRenderableWidget(DashButton.create(Component.literal(text("Показувати", "Показывать", "Visible")
                + " · " + state(DashHudLayout.enabled(DashHudLayout.Widget.WATERMARK))), button -> {
            DashHudLayout.toggle(DashHudLayout.Widget.WATERMARK);
            rebuildWidgets();
        }).bounds(left + 10, top + 36, panelWidth - 20, 20).build());
        addRenderableWidget(new WatermarkSlider(left + 10, top + 62, panelWidth - 20, true));
        addRenderableWidget(new WatermarkSlider(left + 10, top + 88, panelWidth - 20, false));
        addRenderableWidget(DashButton.create(Component.literal("Ping · " + state(HudSettings.watermarkPing())), button -> {
            HudSettings.toggleWatermarkPing();
            rebuildWidgets();
        }).bounds(left + 10, top + 114, column, 20).build());
        addRenderableWidget(DashButton.create(Component.literal("FPS · " + state(HudSettings.watermarkFps())), button -> {
            HudSettings.toggleWatermarkFps();
            rebuildWidgets();
        }).bounds(left + 15 + column, top + 114, column, 20).build());
        addRenderableWidget(DashButton.create(Component.literal(text("Готово", "Готово", "Done")), button -> onClose())
                .bounds(left + 10, top + 142, panelWidth - 20, 20).build());
    }

    private static String state(boolean enabled) {
        return enabled ? text("так", "да", "on") : text("ні", "нет", "off");
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0x90090B13);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        DashShape.frame(graphics, left, top, left + panelWidth, top + 172, 9,
                DashAppearance.MENU_BORDER, DashAppearance.MENU_SURFACE);
        var face = DashTypography.font(font);
        DashUIRenderer.drawHeading(graphics, face, "Watermark", left + 10, top + 10, 0xFFF2F2FC, 1);
        DashUIRenderer.drawString(graphics, face, text("Завжди по центру зверху", "Всегда по центру сверху",
                "Always centered at the top"), left + 10, top + 23, 0xFFABB5CB, false);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        HudSettings.save();
        DashHudLayout.save();
        super.removed();
    }

    private static final class WatermarkSlider extends AbstractSliderButton {
        private final boolean size;

        private WatermarkSlider(int x, int y, int width, boolean size) {
            super(x, y, width, 20, Component.empty(), size
                    ? (DashHudLayout.size(DashHudLayout.Widget.WATERMARK) - DashHudLayout.MIN_SIZE)
                            / (DashHudLayout.MAX_SIZE - DashHudLayout.MIN_SIZE)
                    : (DashHudLayout.opacity(DashHudLayout.Widget.WATERMARK) - DashHudLayout.MIN_OPACITY)
                            / (1 - DashHudLayout.MIN_OPACITY));
            this.size = size;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String label = size ? text("Масштаб", "Масштаб", "Scale") : text("Прозорість", "Прозрачность", "Opacity");
            float amount = size ? DashHudLayout.size(DashHudLayout.Widget.WATERMARK)
                    : DashHudLayout.opacity(DashHudLayout.Widget.WATERMARK);
            setMessage(Component.literal(label + " · " + Math.round(amount * 100) + "%"));
        }

        @Override
        protected void applyValue() {
            if (size) {
                DashHudLayout.size(DashHudLayout.Widget.WATERMARK, (float) (DashHudLayout.MIN_SIZE
                        + value * (DashHudLayout.MAX_SIZE - DashHudLayout.MIN_SIZE)));
            } else {
                DashHudLayout.opacity(DashHudLayout.Widget.WATERMARK,
                        (float) (DashHudLayout.MIN_OPACITY + value * (1 - DashHudLayout.MIN_OPACITY)));
            }
        }

        @Override
        public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            DashShape.fill(graphics, getX(), getY(), getX() + width, getY() + height, 5, DashAppearance.MENU_CONTROL);
            DashShape.fill(graphics, getX(), getY() + height - 3, getX() + (int) Math.round(width * value),
                    getY() + height, 1, DashAppearance.menuAccent());
            DashUIRenderer.drawCenteredString(graphics, DashTypography.font(Minecraft.getInstance().font),
                    getMessage().getString(), getX() + width / 2, getY() + 6, 0xFFF3F5FA);
        }
    }
}
