package com.dash.client.client.core;

/** Absolute visible view and maximum changes, in degrees for one client tick. */
record RotationRequest(float yaw, float pitch, float maxYaw, float maxPitch) {
    boolean valid() {
        return Float.isFinite(yaw) && Float.isFinite(pitch)
                && Float.isFinite(maxYaw) && Float.isFinite(maxPitch)
                && maxYaw >= 0.0F && maxPitch >= 0.0F;
    }
}
