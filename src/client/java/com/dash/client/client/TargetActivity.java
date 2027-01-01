package com.dash.client.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/** Presentation state for a single HUD card. It never selects or controls a combat target. */
final class TargetActivity {
    private static final long VISIBLE_NANOS = 500_000_000L;
    private static final long FADE_NANOS = 150_000_000L;
    private static final long FACE_NANOS = 125_000_000L;

    private static LivingEntity displayed;
    private static long lastSeen;
    private static long firstFrame;
    private static long faceChanged;
    private static long previousFrame;
    private static float health;
    private static float opacity;
    private static float faceOpacity;

    private TargetActivity() {}

    static LivingEntity current() { return displayed; }
    static float health() { return health; }
    static float opacity() { return opacity; }
    static float faceOpacity() { return faceOpacity; }

    static void reset() {
        displayed = null;
        lastSeen = firstFrame = faceChanged = previousFrame = 0;
        health = opacity = faceOpacity = 0;
    }

    // Also release the reference if no HUD frames are rendered (e.g. F1, menus).
    static void tick(Minecraft client) {
        if (displayed != null && (client.player == null || !client.player.isAlive()
                || displayed.level() != client.level || System.nanoTime() - lastSeen >= VISIBLE_NANOS)) {
            reset();
        }
    }

    static void update(LivingEntity active, long now) {
        if (active == null && displayed == null) return;
        if (active != null) {
            if (displayed == null) firstFrame = now;
            if (active != displayed) {
                displayed = active;
                faceChanged = now;
                // A new opponent must never inherit the previous opponent's HP animation.
                health = fraction(active);
            }
            lastSeen = now;
        } else if (now - lastSeen >= VISIBLE_NANOS) {
            reset();
            return;
        }

        // Match the reference's 0.15 blend at 60 FPS without tying animation speed to FPS.
        float blend = 1.0F - (float) Math.exp(-Math.max(0L, now - previousFrame) / 103_000_000.0);
        health += (fraction(displayed) - health) * blend;
        previousFrame = now;
        float visible = smooth((VISIBLE_NANOS - (now - lastSeen)) / (float) FADE_NANOS);
        opacity = smooth((now - firstFrame) / (float) FACE_NANOS) * visible;
        faceOpacity = smooth((now - faceChanged) / (float) FACE_NANOS);
    }

    static float fraction(LivingEntity entity) {
        float ratio = entity.getHealth() / Math.max(1.0F, entity.getMaxHealth());
        return Float.isFinite(ratio) ? Mth.clamp(ratio, 0, 1) : 0;
    }

    private static float smooth(float t) {
        t = Mth.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }
}
