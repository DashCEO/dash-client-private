package com.dash.client.client;

import com.dash.client.client.DashDashboardScreen.Icon;
import com.dash.client.client.render.DashFontManager.Weight;
import java.util.function.Consumer;
import net.glintwein.ui.data.Gradient;
import net.glintwein.ui.render.command.Context;
import net.glintwein.ui.render.command.DrawRectBuilder;
import net.glintwein.ui.render.font.GigaFont;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.ARGB;

/**
 * A single, reusable batch for the flat part of a widget. The atlas consumes the commands
 * synchronously. Minecraft renders item models, effect sprites and portraits afterwards.
 */
final class HudCanvas implements Consumer<Context> {
    static final int WHITE = 0xfff5f8ff;
    static final int MUTED = 0xffb9c8df;
    static final int GREEN = 0xff87f0b8;
    private static final int CAPACITY = 144;
    private static final HudCanvas INSTANCE = new HudCanvas();
    private final int[] left = new int[CAPACITY], top = new int[CAPACITY], width = new int[CAPACITY],
            height = new int[CAPACITY], radius = new int[CAPACITY], color = new int[CAPACITY],
            edge = new int[CAPACITY];
    private final String[] labels = new String[CAPACITY];
    private final float[] sizes = new float[CAPACITY];
    private final Icon[] icons = new Icon[CAPACITY];
    private final GigaFont[] faces = new GigaFont[CAPACITY];
    private GuiGraphics graphics;
    private Font font;
    private int count, x, y, w, h;
    private boolean vanilla;
    private int accent;
    private float fade;
    private static final float SIZE = 9.4F;

    private HudCanvas() {}

    static HudCanvas begin(GuiGraphics g, Font font, int x, int y, int w, int h, float fade) {
        HudCanvas b = INSTANCE;
        b.clear();
        b.graphics = g;
        b.font = font;
        b.x = x;
        b.y = y;
        b.w = w;
        b.h = h;
        b.fade = fade;
        b.vanilla = !DashRenderManager.ready() || font.isBidirectional();
        b.accent = ARGB.srgbLerp(.36F, HudSettings.accent(), 0xffedf5ff);
        return b;
    }

    int accent() { return accent; }
    int measure(String text) { return DashUIRenderer.width(font, text); }

    private int slot(int x, int y, int tint) {
        int i = count++;
        left[i] = x;
        top[i] = y;
        color[i] = DashHud.fade(tint, fade);
        return i;
    }

    void rect(int x, int y, int w, int h, int r, int bg, int border) {
        if (w < 1 || h < 1) return;
        int i = slot(x, y, HudSettings.color(bg));
        width[i] = w;
        height[i] = h;
        radius[i] = r;
        edge[i] = DashHud.fade(HudSettings.color(border), fade);
    }

    void surface(int x, int y, int w, int h) {
        int tone = ARGB.srgbLerp(.14F, 0xff17253c, DashAppearance.background()) & 0xffffff;
        rect(x, y, w, h, Math.min(5, h/2), 0xa9000000 | tone, 0x3daac1df);
    }

    void text(String label, int x, int y, int tint) { text(label,x,y,tint,false); }
    void text(String label, int x, int y, int tint, boolean bold) {
        if (label == null || label.isEmpty()) return;
        int i = slot(x, y, HudSettings.textColor(tint));
        labels[i] = label;
        sizes[i] = SIZE;
        if (!vanilla) {
            GigaFont face = DashRenderManager.FONTS.font(bold ? Weight.SEMIBOLD : Weight.MEDIUM);
            if (face != null && DashRenderManager.FONTS.supports(face, label)) faces[i] = face;
            else vanilla = true;
        }
    }

    void icon(Icon icon, int x, int y, int tint) {
        icons[slot(x, y, HudSettings.textColor(tint))] = icon;
        if (!vanilla && !DashIconManager.has(icon)) vanilla = true;
    }

    void header(String title, Icon symbol, int x, int y, int w, int rowsHeight) {
        String clipped = DashHud.fit(font, title, w - 29);
        int pill = Math.min(w, measure(clipped) + 26);
        int start = x + (w - pill) / 2;
        surface(start, y, pill, 16);
        icon(symbol, start + 5, y + 3, accent);
        text(clipped, start + 18, y + 4, WHITE, true);
        surface(x, y + 19, w, rowsHeight + 6);
    }

    void row(int x, int y, int width, String label, String val, int tint, boolean chip) {
        int end = x + width - 6;
        val = DashHud.fit(font, val, width / 2 - 4);
        int at = end - measure(val);
        if (chip) rect(at - 4, y - 1, end + 3 - at + 4, 11, 3, 0x53070e1f, 0x204e6487);
        int space = at - x - (chip ? 24 : 21);
        int actual = measure(label);
        boolean squeeze = !vanilla && actual > space;
        String fitted = DashHud.fit(font, label, squeeze ? (int)(space * 1.19F) : space);
        if (!fitted.isEmpty()) {
            text(fitted, x + 17, y, WHITE);
            if (squeeze && !vanilla) {
                int i = count-1;
                sizes[i] = Math.min(SIZE,SIZE * space / Math.max(1,measure(fitted)));
                this.width[i] = space;
            }
        }
        text(val, at, y, tint);
    }

    @Override public void accept(Context c) {
        for (int i = 0; i < count; i++) {
            if (labels[i] != null) {
                float size = sizes[i];
                c.drawText(faces[i], labels[i], left[i], top[i] + .5F*(SIZE-size) - size*.26F, size, color[i]);
            } else if (icons[i] != null) {
                DashIconManager.draw(c, icons[i], left[i], top[i], 9, color[i]);
            } else {
                var cmd = DrawRectBuilder.fromXYWH(left[i], top[i], width[i], height[i])
                        .radius(radius[i]).color(Gradient.leftToRight(color[i], color[i]));
                if (edge[i] != 0) cmd.outline(edge[i], .65F);
                c.drawRect(cmd);
            }
        }
    }

    void flush() {
        try {
            if (!vanilla && DashRenderManager.submit(graphics, x-1, y-1, w+2, h+2, this)) return;
            for (int i = 0; i < count; i++) {
                if (labels[i] != null) {
                    String label = sizes[i] < SIZE ? DashHud.fit(font,labels[i],width[i]) : labels[i];
                    DashUIRenderer.drawString(graphics, font, label, left[i], top[i], color[i], false);
                } else if (icons[i] != null) {
                    DashDashboardIcons.draw(graphics, icons[i], left[i], top[i], color[i]);
                } else if (edge[i] != 0) {
                    DashShape.frame(graphics, left[i], top[i], left[i]+width[i], top[i]+height[i], radius[i], edge[i], color[i]);
                } else {
                    DashShape.fill(graphics, left[i], top[i], left[i]+width[i], top[i]+height[i], radius[i], color[i]);
                }
            }
        } finally {
            clear();
        }
    }

    private void clear() {
        for (int i = 0; i < count; i++) {
            faces[i] = null;
            labels[i] = null;
            icons[i] = null;
        }
        graphics = null;
        font = null;
        count = 0;
    }
}
