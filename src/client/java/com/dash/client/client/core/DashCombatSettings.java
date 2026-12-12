package com.dash.client.client.core;

/** Shared validation limits for the imported aura settings; owns no duplicate state. */
public final class DashCombatSettings {
    public static final double MIN_RANGE = 1.0;
    public static final double MAX_RANGE = 6.0;
    public static final double DEFAULT_RANGE = 3.2;
    public static final double MIN_FOV = 1.0;
    public static final double MAX_FOV = 360.0;
    public static final double DEFAULT_FOV = 180.0;
    public static final double MAX_TRACKING_EXTRA = 3.0;

    private DashCombatSettings() {}

    public static double range(double value) {
        return Double.isFinite(value) ? Math.clamp(value, MIN_RANGE, MAX_RANGE) : DEFAULT_RANGE;
    }

    public static double fov(double value) {
        return Double.isFinite(value) ? Math.clamp(value, MIN_FOV, MAX_FOV) : DEFAULT_FOV;
    }

    public static double trackingExtra(double value) {
        return Double.isFinite(value) ? Math.clamp(value, 0.0, MAX_TRACKING_EXTRA) : 0.0;
    }
}
