package com.dash.client.client;

/** Per-run control state. Never modifies player velocity or retains a player reference. */
final class WardenMotion {
    static final int DEFAULT_MOVEMENT = 55;
    static final int DEFAULT_CAMERA = 65;
    private boolean advancing;
    private float yawStep, pitchStep;
    private int turnTick = Integer.MIN_VALUE;

    void reset() {
        advancing = false;
        yawStep = pitchStep = 0;
        turnTick = Integer.MIN_VALUE;
    }

    void release() { advancing = false; }

    /** Use ordinary digital input. Wait for alignment before starting and use a wider
     * tolerance once moving. Ease off before a sharp bend without pulsing W on straights. */
    boolean walk(int percent, boolean levelGround, double distanceToBend, float headingError) {
        float strength = levelGround ? Math.clamp(percent, 0, 100) * .01f : 0f;
        float tolerance = 35;
        if (!advancing) tolerance -= 18 * strength;
        else if (distanceToBend < .4 + .35 * strength) tolerance -= 10 * strength;
        advancing = Math.abs(headingError) < tolerance;
        return advancing;
    }

    void turn(int tick, float yawError, float pitchError, boolean chest, int percent) {
        turn(tick, yawError, pitchError, chest, percent, percent);
    }

    void turn(int tick, float yawError, float pitchError, boolean chest, int percent, int pitchPercent) {
        boolean continuous = turnTick == tick - 1;
        yawStep = step(yawError, continuous ? yawStep : 0, chest ? 30 : 35, percent);
        pitchStep = chest ? step(pitchError, continuous ? pitchStep : 0, 25, pitchPercent) : 0;
        turnTick = tick;
    }

    float yawStep() { return yawStep; }
    float pitchStep() { return pitchStep; }

    private static float step(float error, float previous, float limit, int percent) {
        if (!Float.isFinite(error)) return 0;
        if (percent == 0) return Math.clamp(error, -limit, limit);
        float strength = percent / 100f;
        float cap = limit * (1 - .72f * strength);
        float acceleration = cap * (1 - .72f * strength);
        float desired = Math.clamp(error * (1 - .74f * strength), -cap, cap);
        if (Math.abs(error) < .12f) return error;
        if (error * previous <= 0) previous = 0;
        float next = previous + Math.clamp(desired - previous, -acceleration, acceleration);
        return Math.copySign(Math.min(Math.abs(error), Math.abs(next)), error);
    }

    float cameraOffset(int tick, float partialTick, boolean yaw) {
        if (turnTick != tick || !Float.isFinite(partialTick)) return 0;
        return (yaw ? yawStep : pitchStep) * (1 - Math.clamp(partialTick, 0, 1));
    }
}
