package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.client.render.DashFontManager.Weight;
import com.mojang.blaze3d.opengl.GlTexture;
import net.glintwein.ui.data.Gradient;
import net.glintwein.ui.render.command.DrawRectBuilder;
import net.glintwein.ui.render.command.DrawTextureBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.StringDecomposer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

final class DashHud {
    static final int MUTED = 0xFFB0A5C4;

    private static final int WIDTH = 104;
    private static final int ROW_HEIGHT = 13;
    private static final int TEXT = 0xFFF2EDF9;
    static final int TARGET_WIDTH = 150;
    static final int TARGET_HEIGHT = 36;
    private static final EquipmentSlot[] TARGET_ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final Identifier WATERMARK_LOGO = Identifier.fromNamespaceAndPath(
            "dash-client", "textures/gui/watermark_logo.png");
    private static long watermarkTime;
    private static float watermarkFade;
    private static String watermarkName = "";
    private static String watermarkPing = "";
    private static String watermarkFps = "";
    private static int sampledWatermarkPing = Integer.MIN_VALUE;
    private static int sampledWatermarkFps = Integer.MIN_VALUE;
    private static int sampledWatermarkWidth = 180;
    private static Font watermarkFont;

    private DashHud() {
    }

    static void panel(GuiGraphics graphics, int x, int y, int right, int bottom) {
        int background = HudSettings.color(0xE5000000 | (HudSettings.shade(.04F) & 0xFFFFFF));
        DashShape.frame(graphics, x, y, right, bottom, 5, borderColor(), background);
    }

    private static int borderColor() {
        return HudSettings.color(0x72000000 | (HudSettings.shade(.42F) & 0xFFFFFF));
    }

    static int mutedColor() {
        return HudSettings.isObsidian() ? 0xFFB8C1CC : MUTED;
    }

    static int textColor() {
        return HudSettings.isObsidian() ? 0xFFF4F7FC : TEXT;
    }

    static int valueColor(int color) {
        if (color == MUTED) return mutedColor();
        return HudSettings.isObsidian() && color == HudSettings.secondary() ? textColor() : color;
    }

    static void drawBrand(GuiGraphics graphics, Font vanillaFont, int x, int y) {
        Font font = DashTypography.font(vanillaFont);
        panel(graphics, x, y, x + WIDTH, y + 20);
        int accent = HudSettings.color(HudSettings.accent());
        int secondary = HudSettings.color(HudSettings.isObsidian() ? HudSettings.accent() : HudSettings.secondary());
        int text = HudSettings.textColor(textColor());
        DashShape.fill(graphics, x + 6, y + 4, x + 18, y + 16, 3,
                HudSettings.color(HudSettings.shade(.22F)));
        DashDashboardIcons.draw(graphics, DashDashboardScreen.Icon.DASH, x + 7, y + 5, accent);
        DashUIRenderer.drawString(graphics, font, "DASH CLIENT", x + 23, y + 6, text, false);
        DashShape.fill(graphics, x + 95, y + 8, x + 99, y + 12, 2, secondary);
    }

    static void drawWatermark(GuiGraphics graphics, Minecraft client) {
        if (client.player == null || client.level == null || client.options.hideGui || SaveMode.isPaused()) {
            watermarkFade = 0;
            watermarkTime = 0;
            return;
        }
        long now = System.nanoTime();
        float target = DashHudLayout.enabled(DashHudLayout.Widget.WATERMARK) ? 1 : 0;
        float elapsed = watermarkTime == 0 ? 0 : Math.min(.1F, (now - watermarkTime) * 1.0e-9F);
        watermarkTime = now;
        watermarkFade += (target - watermarkFade) * (1 - (float) Math.exp(-elapsed * 13));
        if (watermarkFade < .005F) return;

        Font font = DashTypography.font(client.font);
        String name = NameProtect.isEnabled() ? "Dash Player" : client.getUser().getName();
        var playerInfo = client.getConnection() == null ? null : client.getConnection().getPlayerInfo(client.player.getUUID());
        int ping = HudSettings.watermarkPing() ? (playerInfo == null ? 0 : Math.max(0, playerInfo.getLatency())) : -1;
        int fps = HudSettings.watermarkFps() ? Math.max(0, client.getFps()) : -1;
        if (font != watermarkFont || !name.equals(watermarkName) || ping != sampledWatermarkPing || fps != sampledWatermarkFps) {
            watermarkFont = font;
            watermarkName = name;
            sampledWatermarkPing = ping;
            sampledWatermarkFps = fps;
            watermarkPing = ping < 0 ? "" : ping + " ms";
            watermarkFps = fps < 0 ? "" : fps + " FPS";
            sampledWatermarkWidth = 58 + DashUIRenderer.width(font, name) + 14;
            if (ping >= 0) sampledWatermarkWidth += 16 + DashUIRenderer.width(font, watermarkPing);
            if (fps >= 0) sampledWatermarkWidth += 16 + DashUIRenderer.width(font, watermarkFps);
            sampledWatermarkWidth = Math.max(260, sampledWatermarkWidth);
        }
        DashHudLayout.beginWatermark(graphics, sampledWatermarkWidth, 25, HudSettings.scale());
        try {
            int textColor = watermarkColor(0xFFF3F2FC);
            Dash2DRenderer.glow(graphics, 0, 0, sampledWatermarkWidth, 25, 12, 5, watermarkColor(0x326B5DFF));
            DashShape.frame(graphics, 0, 0, sampledWatermarkWidth, 25, 12,
                    watermarkColor(0x526D83CB), watermarkColor(0xD3151728));
            graphics.blit(RenderPipelines.GUI_TEXTURED, WATERMARK_LOGO, 8, 4, 0, 0, 18, 18,
                    1254, 1254, 1254, 1254, watermarkColor(0xFFFFFFFF));
            if (NameProtect.isEnabled()) {
                DashShape.fill(graphics, 40, 8, 51, 19, 3, watermarkColor(0xFF464B75));
                DashShape.fill(graphics, 43, 9, 48, 14, 2, watermarkColor(0xFFC7CEEC));
                DashShape.fill(graphics, 41, 15, 50, 19, 2, watermarkColor(0xFF929DCA));
            } else {
                PlayerFaceRenderer.draw(graphics, client.player.getSkin(), 39, 6, 14, watermarkColor(0xFFFFFFFF));
            }
            DashUIRenderer.drawString(graphics, font, watermarkName, 58, 9, textColor, false);
            int x = sampledWatermarkWidth - 14;
            if (fps >= 0) {
                x -= DashUIRenderer.width(font, watermarkFps);
                DashUIRenderer.drawString(graphics, font, watermarkFps, x, 9, textColor, false);
                x -= 16;
            }
            if (ping >= 0) {
                x -= DashUIRenderer.width(font, watermarkPing);
                DashUIRenderer.drawString(graphics, font, watermarkPing, x, 9, textColor, false);
            }
        } finally {
            DashHudLayout.end(graphics);
        }
    }

    private static int watermarkColor(int color) {
        int tinted = HudSettings.color(color);
        return Math.round((tinted >>> 24) * watermarkFade) << 24 | tinted & 0xFFFFFF;
    }

    static void drawMetric(GuiGraphics graphics, Font vanillaFont, int x, int y,
                           String label, String value, int valueTint) {
        Font font = DashTypography.font(vanillaFont);
        panel(graphics, x, y, x + WIDTH, y + ROW_HEIGHT);
        String compactValue = fit(font, value, (WIDTH - 12) * 2 / 3);
        int valueX = x + WIDTH - 6 - DashUIRenderer.width(font, compactValue);
        DashUIRenderer.drawString(graphics, font, fit(font, label, valueX - x - 10),
                x + 6, y + 3, HudSettings.textColor(mutedColor()), false);
        DashUIRenderer.drawString(graphics, font, compactValue, valueX, y + 3,
                HudSettings.textColor(valueColor(valueTint)), false);
    }

    static void drawKeys(GuiGraphics graphics, Minecraft client, int x, int y) {
        Font font = DashTypography.font(client.font);
        panel(graphics, x, y, x + WIDTH, y + ROW_HEIGHT);
        DashUIRenderer.drawString(graphics, font, text("Рух", "Движ.", "Move"), x + 6, y + 3,
                HudSettings.textColor(mutedColor()), false);
        drawKey(graphics, font, x + 44, y, "W", client.options.keyUp.isDown() || MirrorSession.held(client.options.keyUp));
        drawKey(graphics, font, x + 58, y, "A", client.options.keyLeft.isDown() || MirrorSession.held(client.options.keyLeft));
        drawKey(graphics, font, x + 72, y, "S", client.options.keyDown.isDown() || MirrorSession.held(client.options.keyDown));
        drawKey(graphics, font, x + 86, y, "D", client.options.keyRight.isDown() || MirrorSession.held(client.options.keyRight));
    }

    private static void drawKey(GuiGraphics graphics, Font font, int x, int y, String label, boolean pressed) {
        int surface = pressed && HudSettings.isObsidian() ? 0xFF174554 : HudSettings.shade(pressed ? .34F : .10F);
        DashShape.fill(graphics, x, y + 2, x + 12, y + 11, 3, HudSettings.color(surface));
        DashUIRenderer.drawString(graphics, font, label, x + (12 - DashUIRenderer.width(font, label)) / 2, y + 3,
                HudSettings.textColor(pressed ? HudSettings.secondary() : mutedColor()), false);
    }

    static void drawTarget(GuiGraphics graphics, Minecraft client, LivingEntity target) {
        if (client.screen instanceof DashHudEditor) {
            TargetActivity.reset();
            return; // The editor draws its own scaled preview.
        }
        boolean preview = client.screen instanceof ChatScreen;
        if (preview) {
            TargetActivity.reset();
            target = client.player;
        } else {
            TargetActivity.update(target, System.nanoTime());
            target = TargetActivity.current();
        }
        if (target == null || target.level() != client.level || !DashHudLayout.beginTarget(graphics)) return;
        try {
            drawTargetCard(graphics, client, target, preview, 1);
        } finally {
            DashHudLayout.end(graphics);
        }
    }

    /** The preview uses the same local coordinates as the live card, without changing target history. */
    static void drawTargetPreview(GuiGraphics graphics, Minecraft client, float opacity) {
        if (client.player != null) drawTargetCard(graphics, client, client.player, true, opacity);
    }

    private static void drawTargetCard(GuiGraphics graphics, Minecraft client, LivingEntity target,
                                       boolean preview, float opacity) {
        float visibility = preview ? 1 : TargetActivity.opacity();
        float alpha = visibility * opacity;
        if (alpha <= .003F) return;
        drawTargetPanel(graphics, client, alpha, !preview);
        drawPortrait(graphics, client, target, alpha * (preview ? 1 : TargetActivity.faceOpacity()));

        Font font = DashTypography.font(client.font);
        boolean known = !target.isInvisibleTo(client.player) && Float.isFinite(target.getHealth());
        int tenths = Math.round(Math.max(0.0F, target.getHealth()) * 10);
        String amount = tenths % 10 == 0 ? Integer.toString(tenths / 10) : Float.toString(tenths / 10.0F);
        String hp = known ? amount + " HP" : "?? HP";
        int nameWidth = TARGET_WIDTH - 46 - DashUIRenderer.width(font, hp);
        String name = StringDecomposer.getPlainText(NameProtect.mask(target.getName()));
        DashUIRenderer.drawText(graphics, font, fit(font, name, nameWidth), 35, 6.5F,
                fade(HudSettings.textColor(0xFFF7F8FA), alpha), false, Weight.SEMIBOLD, 9.4F, DashUIRenderer.Alignment.LEFT);
        DashUIRenderer.drawText(graphics, font, hp, TARGET_WIDTH - 5, 6.5F,
                fade(HudSettings.textColor(0xFF6EEB82), alpha), false, Weight.SEMIBOLD, 9, DashUIRenderer.Alignment.RIGHT);

        for (int i = 0; i < TARGET_ARMOR.length; i++) {
            int x = 34 + 9 * i;
            ItemStack stack = target.getItemBySlot(TARGET_ARMOR[i]);
            if (stack.isEmpty()) {
                DashShape.fill(graphics, x + 2, 18, x + 6, 22, 2, fade(HudSettings.color(0xC85A6E73), alpha));
            } else {
                drawTargetItem(graphics, target, stack, x, visibility);
            }
        }
        drawTargetItem(graphics, target, target.getMainHandItem(), TARGET_WIDTH - 22, visibility);
        drawTargetItem(graphics, target, target.getOffhandItem(), TARGET_WIDTH - 13, visibility);

        int right = TARGET_WIDTH - 5;
        DashShape.fill(graphics, 35, 27, right, 31, 2, fade(HudSettings.color(0x18FFFFFF), alpha));
        float fraction = preview ? TargetActivity.fraction(target) : TargetActivity.health();
        int fill = known ? Math.round((right - 35) * fraction) : 0;
        int accent = DashHudLayout.accent(DashHudLayout.Widget.TARGET);
        if (fill > 0) {
            DashShape.fill(graphics, 35, 27, 35 + fill, 31, 2,
                    fade(HudSettings.color(accent == 0 ? 0xFF3782F5 : accent), alpha));
        }
    }

    private static int fade(int color, float alpha) {
        return Math.round((color >>> 24) * alpha) << 24 | (color & 0xFFFFFF);
    }

    private static void drawTargetPanel(GuiGraphics graphics, Minecraft client, float alpha, boolean live) {
        int edge = fade(HudSettings.color(0xFF212121), alpha);
        int left = fade(HudSettings.color(0xE20F1211), alpha);
        int right = fade(HudSettings.color(0xE20A0C0B), alpha);
        Dash2DRenderer.shadow(graphics, 0, 1, TARGET_WIDTH, TARGET_HEIGHT, 6, 4, fade(HudSettings.color(0x55000000), alpha));
        if (live && Dash2DRenderer.backdropBlur(HudSettings.blur())) blurTargetPanel(graphics, client, alpha);
        if (!DashRenderManager.submit(graphics, 0, 0, TARGET_WIDTH, TARGET_HEIGHT, context -> context.drawRect(
                DrawRectBuilder.fromXYWH(0, 0, TARGET_WIDTH, TARGET_HEIGHT).radius(6)
                        .color(Gradient.leftToRight(left, right)).outline(edge, .7F)))) {
            DashShape.frame(graphics, 0, 0, TARGET_WIDTH, TARGET_HEIGHT, 6, edge, left);
        }
    }

    // Read the world only in the small rounded card area. Glintwein draws into its existing
    // off-screen GUI atlas before Minecraft composites the HUD; no framebuffer copies are needed.
    private static void blurTargetPanel(GuiGraphics graphics, Minecraft client, float alpha) {
        if (!(client.getMainRenderTarget().getColorTexture() instanceof GlTexture color) || color.isClosed()) return;
        var window = client.getWindow();
        if (window.getWidth() <= 0 || window.getHeight() <= 0) return;
        float dx = (float) window.getGuiScale() / window.getWidth();
        float dy = (float) window.getGuiScale() / window.getHeight();
        var matrix = graphics.pose();
        float u = matrix.m20() * dx;
        float v = 1 - matrix.m21() * dy;
        float w = TARGET_WIDTH * matrix.m00() * dx;
        float h = TARGET_HEIGHT * matrix.m11() * dy;
        int tint = fade(HudSettings.color(0x38FFFFFF), alpha);
        DashRenderManager.submit(graphics, 0, 0, TARGET_WIDTH, TARGET_HEIGHT, context -> {
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    float a = u + x * dx;
                    float b = v + y * dy;
                    context.drawTexture(DrawTextureBuilder.fromXYWH(0, 0, TARGET_WIDTH, TARGET_HEIGHT)
                            .texture(color.glId()).uv(a, b, a + w, b - h).radius(6).color(tint));
                }
            }
        });
    }

    private static void drawPortrait(GuiGraphics graphics, Minecraft client, LivingEntity target, float alpha) {
        if (alpha <= .003F) return;
        if (!(target instanceof AbstractClientPlayer player)) {
            // Mob UV layouts differ from the player skin atlas. In 1.21.11 entity previews
            // use absolute GUI bounds rather than the matrix used by blit/renderItem.
            var matrix = graphics.pose();
            int left = Math.round(matrix.m20() + 5 * matrix.m00());
            int top = Math.round(matrix.m21() + 5 * matrix.m11());
            int right = Math.max(left + 1, Math.round(matrix.m20() + 31 * matrix.m00()));
            int bottom = Math.max(top + 1, Math.round(matrix.m21() + 31 * matrix.m11()));
            float extent = Math.max(.75F, Math.max(target.getBbWidth(), target.getBbHeight()));
            int size = Math.max(1, Math.round(.9F * Math.min(right - left, bottom - top) * alpha / extent));
            InventoryScreen.renderEntityInInventoryFollowsMouse(graphics, left, top, right, bottom, size, 0,
                    (left + right) * .5F, (top + bottom) * .5F, target);
            return;
        }
        var skin = player == client.player && NameProtect.isEnabled() ? DefaultPlayerSkin.getDefaultSkin() : player.getSkin();
        float dt = client.getDeltaTracker().getGameTimeDeltaPartialTick(!player.level().tickRateManager().isEntityFrozen(player));
        int value = 255 - Math.round(115 * Mth.clamp((player.hurtTime - dt) / 10, 0, 1));
        int tint = fade(HudSettings.color(0xFFFF0000 | value << 8 | value), alpha);
        var texture = client.getTextureManager().getTexture(skin.body().texturePath()).getTexture();
        if (texture instanceof GlTexture gl && !gl.isClosed()
                && DashRenderManager.submit(graphics, 5, 5, 26, 26, context -> {
                    context.drawTexture(DrawTextureBuilder.fromXYWH(5, 5, 26, 26)
                            .texture(gl.glId()).uv(8, 8, 8, 8, 64, 64).radius(6).color(tint));
                    context.drawTexture(DrawTextureBuilder.fromXYWH(5, 5, 26, 26)
                            .texture(gl.glId()).uv(40, 8, 8, 8, 64, 64).radius(6).color(tint));
                })) return;
        PlayerFaceRenderer.draw(graphics, skin, 5, 5, 26, tint);
    }

    private static void drawTargetItem(GuiGraphics graphics, LivingEntity target, ItemStack stack, int x, float visibility) {
        if (stack.isEmpty() || visibility < .08F) return;
        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            // The vanilla item renderer has no per-item alpha. Scale about the slot centre during the fade.
            float margin = 4 * (1 - visibility);
            pose.translate(x + margin, 16 + margin).scale(.5F * visibility);
            graphics.renderItem(target, stack, 0, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }

    static String fit(Font font, String text, int width) {
        if (DashUIRenderer.width(font, text) <= width) return text;
        if (DashUIRenderer.width(font, "…") > width) return "";
        int lower = 0;
        int upper = text.codePointCount(0, text.length());
        while (lower < upper) {
            int count = (lower + upper + 1) >>> 1;
            int end = text.offsetByCodePoints(0, count);
            if (DashUIRenderer.width(font, text.substring(0, end) + "…") <= width) {
                lower = count;
            } else {
                upper = count - 1;
            }
        }
        return text.substring(0, text.offsetByCodePoints(0, lower)) + "…";
    }
}
