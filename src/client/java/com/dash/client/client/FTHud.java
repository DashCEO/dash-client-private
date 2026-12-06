package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Compact independent FT panel, drawn with the client's existing typography and shape pipeline. */
final class FTHud {
    private static int lastLineCount;

    private FTHud() {}

    static int lastLineCount() { return lastLineCount; }

    static void render(GuiGraphics graphics, Minecraft client) {
        lastLineCount = 0;
        if (SaveMode.isPaused() || !FTSettings.enabled(FTSettings.Feature.HUD)
                || client.level == null || client.player == null || client.options.hideGui) return;
        List<String> lines = FTHelper.hudLines();
        if (lines.isEmpty()) return;
        var font = DashTypography.font(client.font);
        float scale = (float) FTSettings.hudScale();
        int viewportWidth = client.getWindow().getGuiScaledWidth();
        int viewportHeight = client.getWindow().getGuiScaledHeight();
        int widthLimit = Math.min(284, Math.max(90, (int) ((viewportWidth - 12) / scale)));
        int width = 110;
        int count = Math.min(lines.size(), FTSettings.maxLines());
        count = Math.min(count, Math.max(1, (int) ((viewportHeight - 28) / scale - 20) / 11));
        for (int i = 0; i < count; i++) width = Math.max(width, Math.min(widthLimit, DashUIRenderer.width(font, lines.get(i)) + 14));
        int height = 20 + count * 11;
        int x = Math.max(3, (int) ((viewportWidth - width * scale - 6) * FTSettings.hudX() / 100));
        int y = Math.max(3, (int) ((viewportHeight - height * scale - 6) * FTSettings.hudY() / 100));
        int alpha = (int) Math.round(FTSettings.opacity() * 225);
        int background = (alpha << 24) | (HudSettings.shade(.045F) & 0xFFFFFF);
        int border = ((int) (alpha * .45) << 24) | (HudSettings.shade(.42F) & 0xFFFFFF);
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) x, (float) y);
        graphics.pose().scale(scale, scale);
        try {
            DashShape.frame(graphics, 0, 0, width, height, 5, border, background);
            DashUIRenderer.drawString(graphics, font, "FT HELPER", 7, 5, HudSettings.color(HudSettings.accent()), false);
            String details = text("дані предметів", "данные предметов", "observed data");
            DashUIRenderer.drawString(graphics, font, DashHud.fit(font, details, width - 87), 80, 5,
                    HudSettings.textColor(DashHud.mutedColor()), false);
            for (int i = 0; i < count; i++) {
                String raw = lines.get(i);
                String safe = NameProtect.mask(net.minecraft.network.chat.Component.literal(raw)).getString();
                DashUIRenderer.drawString(graphics, font, DashHud.fit(font, safe, width - 14), 7, 18 + i * 11,
                        HudSettings.textColor(i == 0 ? DashHud.textColor() : DashHud.mutedColor()), false);
            }
            lastLineCount = count;
        } finally {
            graphics.pose().popMatrix();
        }
    }
}
