package com.dash.client.client;

import com.dash.client.client.render.DashGraphicsSettings;
import net.glintwein.ui.data.BorderRadius;
import net.glintwein.ui.data.Gradient;
import net.glintwein.ui.render.command.DrawRectBuilder;
import net.glintwein.ui.render.command.DrawShadowBuilder;
import net.minecraft.client.gui.GuiGraphics;

/** Glintwein shapes and effects submitted through Minecraft's GUI transform and scissor. */
public final class Dash2DRenderer {
    private Dash2DRenderer() {}

    static boolean rectangle(GuiGraphics graphics, int x, int y, int width, int height, float radius, int color) {
        return DashRenderManager.submit(graphics, x, y, width, height,
                context -> context.drawRect(x, y, width, height, BorderRadius.of(radius), color));
    }

    static boolean frame(GuiGraphics graphics, int x, int y, int width, int height,
                         float radius, int edge, int color) {
        if ((edge | color) >>> 24 == 0) {
            return true;
        }
        return DashRenderManager.submit(graphics, x, y, width, height,
                context -> context.drawRect(DrawRectBuilder.fromXYWH(x, y, width, height)
                        .radius(radius).color(color).outline(edge, 1.0F)));
    }

    public static void gradient(GuiGraphics graphics, int x, int y, int width, int height, float radius,
                                int topLeft, int topRight, int bottomRight, int bottomLeft) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (!DashRenderManager.submit(graphics, x, y, width, height, context ->
                context.drawRect(x, y, width, height, BorderRadius.of(radius),
                        Gradient.fromCorners(topLeft, topRight, bottomRight, bottomLeft)))) {
            graphics.fillGradient(x, y, x + width, y + height, topLeft, bottomLeft);
        }
    }

    public static void shadow(GuiGraphics graphics, int x, int y, int width, int height,
                              float radius, float spread, int color) {
        if (width <= 0 || height <= 0 || spread <= 0 || color >>> 24 == 0) {
            return;
        }
        int padding = (int) Math.ceil(spread) + 2;
        DashRenderManager.submit(graphics, x - padding, y - padding, width + 2 * padding, height + 2 * padding,
                context -> context.drawShadow(DrawShadowBuilder.fromXYWH(x, y, width, height)
                        .radius(radius).blurRadius(spread).color(color)));
    }

    public static void glow(GuiGraphics graphics, int x, int y, int width, int height,
                            float radius, float spread, int color) {
        var settings = DashGraphicsSettings.current();
        if (settings.postProcessing() && settings.bloom()) {
            shadow(graphics, x, y, width, height, radius, spread, color);
        }
    }

    static boolean backdropBlur(boolean requested) {
        return requested && DashGraphicsSettings.current().postProcessing();
    }
}
