package com.dash.client.client;

import com.dash.client.client.render.DashFontManager.Weight;
import net.glintwein.ui.render.font.GigaFont;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import java.util.Optional;

/** Rendering and measurement for Dash-owned GUI content. */
public final class DashUIRenderer {
    private static final float TEXT_SIZE = 9.4F;
    private static final int TEXT_GUTTER = 2;

    public enum Alignment { LEFT, CENTER, RIGHT }

    private DashUIRenderer() {}

    public static int width(Font vanilla, String value) {
        GigaFont font = font(vanilla, value, Weight.MEDIUM);
        return font == null ? vanilla.width(value) : (int) Math.ceil(font.getWidth(value, TEXT_SIZE));
    }

    public static int width(Font vanilla, Component value) {
        return isPlain(value) ? width(vanilla, value.getString()) : vanilla.width(value);
    }

    public static int width(Font vanilla, FormattedCharSequence value) {
        return vanilla.width(value);
    }

    public static void drawString(GuiGraphics graphics, Font vanilla, Component value,
                                  float x, float y, int color, boolean shadow) {
        if (isPlain(value)) {
            drawString(graphics, vanilla, value.getString(), x, y, color, shadow);
        } else {
            graphics.drawString(vanilla, value, Math.round(x), Math.round(y), color, shadow);
        }
    }

    public static void drawString(GuiGraphics graphics, Font vanilla, FormattedCharSequence value,
                                  float x, float y, int color, boolean shadow) {
        graphics.drawString(vanilla, value, Math.round(x), Math.round(y), color, shadow);
    }

    public static void drawString(GuiGraphics graphics, Font vanilla, String value,
                                  float x, float y, int color, boolean shadow) {
        drawText(graphics, vanilla, value, x, y, color, shadow, Weight.MEDIUM, TEXT_SIZE, Alignment.LEFT);
    }

    public static void drawCenteredString(GuiGraphics graphics, Font vanilla, String value,
                                          int centerX, int y, int color) {
        drawText(graphics, vanilla, value, centerX, y, color, true, Weight.MEDIUM, TEXT_SIZE, Alignment.CENTER);
    }

    static void drawHeading(GuiGraphics graphics, Font vanilla, String value, int x, int y, int color,
                            float scale) {
        drawText(graphics, vanilla, value, x, y, color, false, Weight.SEMIBOLD,
                TEXT_SIZE * scale, Alignment.LEFT);
    }

    public static void drawText(GuiGraphics graphics, Font vanilla, String value, float x, float y, int color,
                                boolean shadow, Weight weight, float size, Alignment alignment) {
        if (value == null || value.isEmpty() || color >>> 24 == 0) {
            return;
        }
        GigaFont font = font(vanilla, value, weight);
        if (font != null) {
            float advance = font.getWidth(value, size);
            float left = alignedX(x, advance, alignment);
            float top = y - size * 0.26F;
            int boxX = (int) Math.floor(left) - TEXT_GUTTER;
            int boxY = (int) Math.floor(top) - TEXT_GUTTER;
            int boxWidth = (int) Math.ceil(left + advance) - boxX + TEXT_GUTTER + 1;
            int boxHeight = (int) Math.ceil(top + font.getHeight(size)) - boxY + TEXT_GUTTER + 1;
            if (DashRenderManager.submit(graphics, boxX, boxY, boxWidth, boxHeight, context -> {
                if (shadow) {
                    int shadowColor = (color & 0xFF000000) | ((color & 0x00FCFCFC) >>> 2);
                    context.drawText(font, value, left + 1, top + 1, size, shadowColor);
                }
                context.drawText(font, value, left, top, size, color);
            })) {
                return;
            }
        }
        graphics.drawString(vanilla, value, Math.round(alignedX(x, vanilla.width(value), alignment)),
                Math.round(y), color, shadow);
    }

    static boolean icon(GuiGraphics graphics, DashDashboardScreen.Icon icon,
                        float x, float y, float size, int color) {
        if (color >>> 24 == 0) {
            return true;
        }
        if (!DashRenderManager.ready() || !DashIconManager.has(icon)) {
            return false;
        }
        int left = (int) Math.floor(x);
        int top = (int) Math.floor(y);
        return DashRenderManager.submit(graphics, left, top,
                (int) Math.ceil(x + size) - left, (int) Math.ceil(y + size) - top,
                context -> DashIconManager.draw(context, icon, x, y, size, color));
    }

    private static GigaFont font(Font vanilla, String text, Weight weight) {
        if (vanilla.isBidirectional() || !DashRenderManager.ready()) {
            return null;
        }
        GigaFont font = DashRenderManager.FONTS.font(weight);
        return font != null && DashRenderManager.FONTS.supports(font, text) ? font : null;
    }

    private static boolean isPlain(Component value) {
        return value.visit((style, part) -> style.isEmpty() ? Optional.empty() : Optional.of(false), Style.EMPTY)
                .orElse(true);
    }

    private static float alignedX(float x, float width, Alignment alignment) {
        return switch (alignment) {
            case LEFT -> x;
            case CENTER -> x - width / 2;
            case RIGHT -> x - width;
        };
    }
}
