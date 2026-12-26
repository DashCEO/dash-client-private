package com.dash.client.client;

/** Per-run control state. Never modifies player velocity or retains a player reference. */
final class WardenMotion {
    static final int DEFAULT_MOVEMENT = 55;
    static final int DEFAULT_CAMERA = 65;
    private float forward;
    private float yawStep, pitchStep;
    private int turnTick = Integer.MIN_VALUE;

    void reset() {
        forward = yawStep = pitchStep = 0;
        turnTick = Integer.MIN_VALUE;
    }

    float forward() { return forward; }
    void release() { forward = 0; }

    void walk(int percent, boolean levelGround, double distanceToBend, float headingError) {
        if (percent == 0 || !levelGround) {
            forward = 1;
            return;
        }
        float strength = percent / 100f;
        // Ease in after a stop. Slow before a bend or the final braking zone only,
        // never at each intermediate block of a straight path.
        float ramp = Math.min(1, forward + 1 / (1 + 5 * strength));
        float brake = (float) Math.clamp((distanceToBend - .39) / .78, 0, 1);
        float steer = Math.clamp(1 - Math.abs(headingError) / 35f, 0f, 1f);
        float ceiling = 1 - .72f * strength * (1 - Math.min(brake, steer));
        forward = Math.min(ramp, ceiling);
    }

    void turn(int tick, float yawError, float pitchError, boolean chest, int percent) {
        boolean continuous = turnTick == tick - 1;
        yawStep = step(yawError, continuous ? yawStep : 0, chest ? 30 : 35, percent);
        pitchStep = chest ? step(pitchError, continuous ? pitchStep : 0, 25, percent) : 0;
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
