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
        for (String line : lines) width = Math.max(width, Math.min(260, DashUIRenderer.width(font,line) + 12));
        int height = DashHud.listHeight(lines.size());
        float x = (float) (config.hudX() * Math.max(0, graphics.guiWidth() - width));
        float y = (float) (config.hudY() * Math.max(0, graphics.guiHeight() - height));
        if (!DashHudLayout.beginProjected(graphics, DashHudLayout.Widget.HELPER, x, y, width, height, (float) config.hudScale())) return;
        try {
            var b = HudCanvas.begin(graphics,font,0,0,width,height,(float)config.hudOpacity());
            b.header("FT Helper", DashDashboardScreen.Icon.PIN,0,0,width,lines.size()*DashHud.rowHeight());
            int rowY = DashHud.LIST_TOP;
            for (String line : lines) {
                b.text(DashHud.fit(font,line,width-12),6,rowY,DashHudLayout.accentOr(config.color()) | 0xff000000);
                rowY += DashHud.rowHeight();
            }
            b.flush();
        } finally { DashHudLayout.end(graphics); }
    }
}
