package com.dash.client.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

/** A Dash control with Minecraft's button input, tooltip and narration behavior. */
final class DashButton extends Button {
    private static final int LABEL_PADDING = 3;
    private static final int TEXT = 0xFFF2EEFF;
    private static final int INACTIVE = 0xFFACA4B6;
    private static final int HOVER_FILL = 0xFF30283D;

    private DashButton(int x, int y, int width, int height, Component label, OnPress press) {
        super(x, y, width, height, label, press, DEFAULT_NARRATION);
    }

    static Builder create(Component label, OnPress press) {
        return new Builder(label, press);
    }

    @Override
    protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        int right = getRight();
        int bottom = getBottom();
        boolean hot = active && isHoveredOrFocused();
        int edge = hot ? DashAppearance.menuAccent() : DashAppearance.MENU_BORDER;
        int fill = hot ? HOVER_FILL : DashAppearance.MENU_CONTROL;
        DashShape.frame(graphics, x, y, right, bottom, Math.min(DashAppearance.cornerRadius(), 6),
                withAlpha(edge), withAlpha(fill));

        int leftInset = x + LABEL_PADDING;
        int rightInset = right - LABEL_PADDING;
        if (leftInset >= rightInset) return;
        Font font = DashTypography.font(Minecraft.getInstance().font);
        int labelWidth = DashUIRenderer.width(font, message);
        int labelY = y + (getHeight() - font.lineHeight) / 2 + 1;
        int color = withAlpha(active ? TEXT : INACTIVE);
        int clippedPixels = labelWidth - (rightInset - leftInset);
        if (clippedPixels <= 0) {
            DashUIRenderer.drawString(graphics, font, message, x + (getWidth() - labelWidth) / 2,
                    labelY, color, false);
            return;
        }
        double period = Math.max(clippedPixels * ActiveTextCollector.PERIOD_PER_SCROLLED_PIXEL,
                ActiveTextCollector.MIN_SCROLL_PERIOD);
        double phase = 2 * Math.PI * Util.getMillis() / (1000.0 * period);
        double scroll = (Math.sin(Math.PI / 2 * Math.cos(phase)) + 1) / 2;
        graphics.enableScissor(leftInset, y, rightInset, bottom);
        try {
            DashUIRenderer.drawString(graphics, font, message, leftInset - (int) (scroll * clippedPixels),
                    labelY, color, false);
        } finally {
            graphics.disableScissor();
        }
    }

    private int withAlpha(int color) {
        return Math.round((color >>> 24) * getAlpha()) << 24 | color & 0xFFFFFF;
    }

    static final class Builder {
        private final Component label;
        private final OnPress press;
        private int x;
        private int y;
        private int width = DEFAULT_WIDTH;
        private int height = DEFAULT_HEIGHT;

        private Builder(Component label, OnPress press) {
            this.label = label;
            this.press = press;
        }

        Builder bounds(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            return this;
        }

        DashButton build() {
            return new DashButton(x, y, width, height, label, press);
        }
    }
}
