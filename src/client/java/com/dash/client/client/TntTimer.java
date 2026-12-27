package com.dash.client.client;

import com.dash.client.DashClient;
import com.dash.client.client.render.DashFontManager.Weight;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.glintwein.ui.render.font.GigaFont;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

final class TntTimer {
    private static final Path CONFIG = com.dash.client.client.DashConfigSession.root().resolve("dash-tnt-timer.properties");
    private static final ItemStack TNT_ICON = new ItemStack(Items.TNT);
    private static final ArrayList<PrimedTnt> nearby = new ArrayList<>();
    private static final Map<Integer, Float> scales = new HashMap<>();
    private static final Set<Integer> visibleIds = new HashSet<>();
    private static final String[] labels = new String[201];
    private static final float TEXT_SIZE = 14F;

    private static boolean enabled;
    private static double scale = .3;
    private static ClientLevel trackedLevel;
    private static long previousFrame;

    private TntTimer() {}

    static void register() {
        try {
            Properties values = VisualBindings.load(CONFIG);
            enabled = Boolean.parseBoolean(values.getProperty("enabled", "false"));
            scale = normalizedScale(Double.parseDouble(values.getProperty("scale", ".3")));
        } catch (IOException | IllegalArgumentException error) {
            DashClient.LOGGER.warn("Could not read TNT Timer settings", error);
        }
        ClientTickEvents.END_CLIENT_TICK.register(TntTimer::tick);
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR, DashClient.id("tnt_timer"), TntTimer::render);
    }

    static void capture(java.util.Properties profile) {
        profile.setProperty("tntTimer.scale", Double.toString(scale()));
    }

    static boolean apply(java.util.Properties profile) {
        if (!profile.containsKey("tntTimer.scale")) return true;
        try {
            return setScale(Double.parseDouble(profile.getProperty("tntTimer.scale")));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    static boolean isEnabled() { return enabled; }

    static double scale() { return scale; }

    static boolean setScale(double value) {
        if (SaveMode.isPaused() || !Double.isFinite(value)) return false;
        double next = normalizedScale(value);
        return scale == next || save(enabled, next);
    }

    static void toggle() {
        if (!SaveMode.isPaused() && save(!enabled, scale)) reset();
    }

    private static double normalizedScale(double value) {
        return Double.isFinite(value) ? Math.round(Mth.clamp(value, .1, 1) * 10) / 10.0 : .3;
    }

    private static boolean save(boolean nextEnabled, double nextScale) {
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(nextEnabled));
        values.setProperty("scale", Double.toString(nextScale));
        try {
            VisualBindings.save(CONFIG, values, "DashVisuals TNT Timer");
            enabled = nextEnabled;
            scale = nextScale;
            return true;
        } catch (IOException error) {
            DashClient.LOGGER.warn("Could not save TNT Timer settings", error);
            return false;
        }
    }

    static void reset() {
        nearby.clear();
        scales.clear();
        visibleIds.clear();
        trackedLevel = null;
        previousFrame = 0;
    }

    static void tick(Minecraft client) {
        if (!enabled || SaveMode.isPaused() || client.player == null || client.level == null) {
            if (trackedLevel != null) reset();
            return;
        }
        if (client.level != trackedLevel) {
            reset();
            trackedLevel = client.level;
        }
        nearby.clear();
        for (var entity : trackedLevel.entitiesForRendering()) {
            if (entity instanceof PrimedTnt tnt && active(tnt)) nearby.add(tnt);
        }
    }

    private static boolean active(PrimedTnt tnt) {
        return !tnt.isRemoved() && tnt.getFuse() >= 0;
    }

    static void render(GuiGraphics graphics, DeltaTracker ticks) {
        if (!enabled || SaveMode.isPaused()) return;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null || client.level != trackedLevel || client.options.hideGui) return;
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        long now = System.nanoTime();
        float elapsed = previousFrame == 0 ? .016F : Math.min((now - previousFrame) * 1.0E-9F, .1F);
        previousFrame = now;
        visibleIds.clear();
        Vec3 eye = camera.position();
        var up = camera.upVector();
        var tickRate = trackedLevel.tickRateManager();
        for (PrimedTnt tnt : nearby) {
            if (!active(tnt)) continue;
            visibleIds.add(tnt.getId());
            float partial = ticks.getGameTimeDeltaPartialTick(!tickRate.isEntityFrozen(tnt));
            Vec3 anchor = tnt.getPosition(partial).add(0, 1.5, 0);
            var forward = camera.forwardVector();
            double depth = (anchor.x - eye.x) * forward.x() + (anchor.y - eye.y) * forward.y()
                    + (anchor.z - eye.z) * forward.z();
            if (!(depth > 0.05)) continue;
            Vec3 projected = client.gameRenderer.projectPointToScreen(anchor);
            double distance = tnt.position().distanceTo(eye);
            float desired = (float) Math.clamp(distance * .0025F, .02F, .1F) * (float) scale;
            float previous = scales.getOrDefault(tnt.getId(), desired);
            float smoothed = previous + (desired - previous) * Math.min(1F, elapsed * 10F);
            scales.put(tnt.getId(), smoothed);
            if (!(Math.abs(projected.x) <= 1.0 && Math.abs(projected.y) <= 1.0)) continue;
            Vec3 unitUp = client.gameRenderer.projectPointToScreen(anchor.add(up.x(), up.y(), up.z()));
            float pixelsPerWorldUnit = (float) Math.abs((unitUp.y - projected.y) * graphics.guiHeight() * .5);
            float projectedScale = pixelsPerWorldUnit * smoothed;
            if (!Float.isFinite(projectedScale) || projectedScale <= 0) continue;
            float x = (float) ((projected.x + 1) * graphics.guiWidth() * .5);
            float y = (float) ((1 - projected.y) * graphics.guiHeight() * .5);
            drawLabel(graphics, client, x, y, projectedScale, label(tnt.getFuse()));
        }
        scales.keySet().retainAll(visibleIds);
    }

    private static void drawLabel(GuiGraphics graphics, Minecraft client, float centerX, float centerY,
                                  float projectedScale, String text) {
        var font = DashTypography.font(client.font);
        GigaFont msdf = DashRenderManager.ready() ? DashRenderManager.FONTS.font(Weight.MEDIUM) : null;
        if (msdf != null && !DashRenderManager.FONTS.supports(msdf, text)) msdf = null;
        float textWidth = msdf == null ? font.width(text) * TEXT_SIZE / 9F : msdf.getWidth(text, TEXT_SIZE);
        int width = (int) Math.ceil(textWidth + 42);
        int left = -width / 2;
        graphics.pose().pushMatrix();
        graphics.pose().translate(centerX, centerY).scale(projectedScale);
        try {
            DashShape.fill(graphics, left, -13, left + width, 13, 8,
                    DashAppearance.panel(DashAppearance.background()));
            graphics.renderItem(TNT_ICON, left + 10, -8);
            if (msdf != null) {
                DashUIRenderer.drawText(graphics, font, text, left + 32, -8.5F, 0xFFFFFFFF, false,
                        Weight.MEDIUM, TEXT_SIZE, DashUIRenderer.Alignment.LEFT);
            } else {
                graphics.pose().pushMatrix();
                graphics.pose().translate(left + 32F, -8.5F).scale(TEXT_SIZE / 9F);
                try {
                    graphics.drawString(font, text, 0, 0, 0xFFFFFFFF, false);
                } finally {
                    graphics.pose().popMatrix();
                }
            }
        } finally {
            graphics.pose().popMatrix();
        }
    }

    private static String label(int fuse) {
        int ticks = Math.max(0, fuse);
        if (ticks < labels.length && labels[ticks] != null) return labels[ticks];
        double seconds = ticks / 20.0;
        String value = seconds < 10 ? String.format("%.1fc", seconds) : String.format("%dc", (int) seconds);
        if (ticks < labels.length) labels[ticks] = value;
        return value;
    }
}
