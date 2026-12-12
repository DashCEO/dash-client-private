package com.dash.client.client;

import com.dash.client.client.helper.FTHelper;
import com.dash.client.client.helper.HelperConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Bridges helper data to Dash's existing movable HUD layout and typography. */
final class HelperHUD {
    private HelperHUD() {}

    static void render(GuiGraphics graphics, Minecraft client) {
        var config = HelperConfig.get();
        if (!FTHelper.isEnabled() || !config.hud() || SaveMode.isPaused() || client.level == null
                || client.player == null || client.options.hideGui || FTHelper.lines().isEmpty()) return;
        var font = DashTypography.font(client.font);
        var lines = FTHelper.lines();
        int width = 110;
        for (String line : lines) width = Math.max(width, Math.min(260, font.width(line) + 12));
        int height = 19 + lines.size() * 11;
        float x = (float) (config.hudX() * Math.max(0, graphics.guiWidth() - width));
        float y = (float) (config.hudY() * Math.max(0, graphics.guiHeight() - height));
        if (!DashHudLayout.beginProjected(graphics, DashHudLayout.Widget.HELPER, x, y, width, height, (float) config.hudScale())) return;
        try {
            int alpha = (int) Math.round(config.hudOpacity() * 255);
            int background = HudSettings.color(((int) Math.round(config.hudOpacity() * 229) << 24)
                    | (HudSettings.shade(.04F) & 0xffffff));
            int border = HudSettings.color(((int) Math.round(config.hudOpacity() * 114) << 24)
                    | (HudSettings.shade(.42F) & 0xffffff));
            DashShape.frame(graphics, 0, 0, width, height, 5, border, background);
            graphics.drawString(font, "FT Helper", 6, 4,
                    HudSettings.textColor((alpha << 24) | (DashHudLayout.accentOr(config.color()) & 0xffffff)), false);
            int rowY = 17;
            for (String line : lines) {
                String visible = font.plainSubstrByWidth(line, width - 12);
                graphics.drawString(font, visible, 6, rowY, HudSettings.textColor((alpha << 24) | 0xe1e6ed), false);
                rowY += 11;
            }
        } finally { DashHudLayout.end(graphics); }
    }
}
