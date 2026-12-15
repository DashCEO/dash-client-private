package com.dash.client.client.core;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

final class RotationMath {
    private RotationMath() {}

    record Step(float yaw, float pitch, float remainderYaw, float remainderPitch) {}

    static float difference(float from, float to) {
        // Subtract in double so even opposite finite float extremes cannot overflow.
        return (float) Mth.wrapDegrees((double) to - from);
    }

    // Direction to the nearest point is ill-defined when the two footprints intersect.
    // Fade both prediction and turning over the next body width, irrespective of attack timing.
    static float clearance(AABB player, AABB target) {
        double dx = Math.max(0, Math.max(player.minX - target.maxX, target.minX - player.maxX));
        double dz = Math.max(0, Math.max(player.minZ - target.maxZ, target.minZ - player.maxZ));
        double width = Math.max(0.01, Math.max(player.getXsize(), player.getZsize()));
        double t = Math.min(1, Math.hypot(dx, dz) / width);
        return (float) (t * t * (3 - 2 * t));
    }

    static RotationRequest funTime(float yaw, float pitch, float goalYaw, float goalPitch,
                                   boolean moving, float heading, float clearance,
                                   float lastYawStep, float lastPitchStep) {
        if (!(clearance > 0 && clearance <= 1)) return null;
        float yawError = difference(yaw, goalYaw);
        if (moving) {
            // Vanilla uses yaw to orient WASD. Limit the TOTAL change in that basis, not
            // just its per-tick rate. Never follow a passing target into a U-turn.
            float target = difference(heading, goalYaw);
            float current = difference(heading, yaw);
            if (Math.abs(target) >= 90F || Math.abs(current) > 12.001F) return null;
            yawError = Mth.clamp(target, -12F, 12F) - current;
        }
        float pitchError = Mth.clamp(goalPitch, -90F, 90F) - pitch;
        float yawLimit = Math.min(Math.abs(yawError), (moving ? 4F : 16F) * clearance);
        float pitchLimit = Math.min(Math.abs(pitchError), 10F * clearance);
        float dy = ease(yawError, lastYawStep, yawLimit, 6F, clearance);
        float dp = ease(pitchError, lastPitchStep, pitchLimit, 4F, clearance);
        RotationRequest request = new RotationRequest(yaw + dy, pitch + dp, yawLimit, pitchLimit);
        return request.valid() ? request : null;
    }

    private static float ease(float error, float previous, float limit, float acceleration, float clearance) {
        float desired = error * 0.42F * clearance;
        float next = previous + Mth.clamp(desired - previous, -acceleration, acceleration);
        return Math.copySign(Mth.clamp(Math.signum(error) * next, 0F, limit), error);
    }

    static Step step(float yaw, float pitch, RotationRequest request, double sensitivity,
                     float previousYawError, float previousPitchError) {
        if (request == null || !request.valid() || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                || !Double.isFinite(sensitivity) || !Float.isFinite(previousYawError)
                || !Float.isFinite(previousPitchError)) return null;
        double f = Mth.clamp(sensitivity, 0.0, 1.0) * 0.6 + 0.2;
        double unit = f * f * f * 1.2;
        float yawLimit = Math.min(request.maxYaw(), 180.0F);
        float pitchLimit = Math.min(request.maxPitch(), 180.0F);
        float dy = Mth.clamp(difference(yaw, request.yaw()) + previousYawError, -yawLimit, yawLimit);
        float dp = Mth.clamp(Mth.clamp(request.pitch(), -90F, 90F) - pitch + previousPitchError,
                -pitchLimit, pitchLimit);
        float sy = quantize(dy, yawLimit, unit);
        float sp = quantize(dp, pitchLimit, unit);
        // Leave yaw continuous for vanilla interpolation, including a crossing of +/-180.
        float nextPitch = Mth.clamp(pitch + sp, -90F, 90F);
        return new Step(yaw + sy, nextPitch, dy - sy, Math.abs(nextPitch) == 90F ? 0F : dp - sp);
    }

    private static float quantize(float delta, float limit, double unit) {
        float magnitude = (float) (Math.round(Math.abs(delta) / unit) * unit);
        return Math.copySign(Math.min(magnitude, limit), delta);
    }
}
