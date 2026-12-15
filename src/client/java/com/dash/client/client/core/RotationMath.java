package com.dash.client.client.core;

import net.minecraft.util.Mth;

final class RotationMath {
    private RotationMath() {}

    record Step(float yaw, float pitch, float remainderYaw, float remainderPitch) {}

    static float difference(float from, float to) {
        // Subtract in double so even opposite finite float extremes cannot overflow.
        return (float) Mth.wrapDegrees((double) to - from);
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
