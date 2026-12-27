package com.dash.client.client;

/** Per-run control state. Never modifies player velocity or retains a player reference. */
final class WardenMotion {
    static final int DEFAULT_MOVEMENT = 55;
    static final int DEFAULT_CAMERA = 65;
    private boolean advancing;
    private float yawStep, pitchStep;
    private int turnTick = Integer.MIN_VALUE;
    private WardenTurns.Curve curve;
    private double arc, elapsed, duration;
    private float lateral;
    private int straightTicks;
    private int lastDrive = Integer.MIN_VALUE;

    void reset() {
        advancing = false;
        yawStep = pitchStep = 0;
        turnTick = Integer.MIN_VALUE;
        lastDrive = Integer.MIN_VALUE;
        straightTicks = 0;
        lateral = 0;
        endArc();
    }

    void release() { advancing = false; }

    private void endArc() {
        arc = elapsed = duration = 0;
        curve = null;
    }

    /** Apply the demonstrated angular speed and acceleration to the live goal.
     * Re-target a moving endpoint without replaying a previous world's angles. */
    void follow(int tick, WardenStyle style, WardenStyle.Scene scene, float yawError, float pitchError,
                int manual) {
        if (turnTick == tick) return;
        if (!Float.isFinite(yawError) || !Float.isFinite(pitchError)) { reset(); return; }
        if (turnTick != tick - 1) {
            yawStep = pitchStep = 0;
            endArc();
        }
        boolean chest = scene == WardenStyle.Scene.CHEST;
        double yawRate = Math.clamp(style.stride(scene, WardenStyle.Metric.YAW, 11 - manual * .075), 2.5, 19);
        // A small demonstrated tilt must not use up the whole opening deadline
        // if the next chest is on the opposite side of a steep climb.
        double tiltRate = Math.clamp(style.stride(scene, WardenStyle.Metric.PITCH, 6 - manual * .04),
                chest ? Math.max(1.5, Math.min(9, Math.abs(pitchError) / 18.0)) : 1, 9);
        double angle = Math.abs(yawError);
        if (arc * yawError < 0 || angle < 1 || elapsed >= duration) endArc();
        if (arc == 0 && angle >= 8) {
            WardenTurns turns = style.turns(scene);
            arc = yawError;
            curve = turns == null ? null : turns.closest(angle);
            double nominal = angle / yawRate;
            double ticks = curve == null ? nominal : .8 * curve.ticks(angle) + .2 * nominal;
            duration = Math.clamp(ticks, Math.max(3, angle / 18), Math.clamp(nominal * 1.55 + 2, 3, 48));
        }
        double arcLift = 0;
        double requested = angle * .37;
        if (arc != 0) {
            double phase = ++elapsed / duration;
            phase = Math.min(1, phase);
            double smooth = phase * phase * (3 - 2 * phase);
            double progress = curve == null ? smooth : .72 * curve.at(phase) + .28 * smooth;
            // Correct against the remaining angle, not the previous mouse delta.
            requested = Math.max(0, angle - Math.abs(arc) * (1 - progress));
            if (!chest && curve != null) arcLift = curve.tilt(phase);
        }
        double limit = Math.min(chest ? 19 : 24, yawRate * 1.95);
        yawStep = approach(yawError, yawStep, requested, limit, Math.max(1.1, yawRate * .58));
        float dy = (float) (pitchError + arcLift);
        pitchStep = approach(dy, pitchStep, Math.abs(dy) * (chest ? .32 : .23),
                tiltRate * 1.8, Math.max(.35, tiltRate * .7));
        turnTick = tick;
    }

    private static float approach(float error, float previous, double request, double limit, double acceleration) {
        if (Math.abs(error) < .1) return error;
        double speed = previous * error > 0 ? Math.abs(previous) : 0;
        double target = Math.min(limit, Math.max(.09, request));
        double next = speed + Math.clamp(target - speed, -acceleration, acceleration);
        return (float) Math.copySign(Math.min(Math.abs(error), next), error);
    }

    // Use the same scene and clearance as direction(). A wider camera lead
    // requires a usable diagonal input, including after a complete stop.
    static float approachOffset(WardenStyle style, boolean wide, float offset, float blend) {
        float limit = wide && style.stride(WardenStyle.Scene.CHEST, WardenStyle.Metric.STRAFE, 0) >= .06 ? 43 : 14;
        return Math.clamp(offset, -limit, limit) * blend;
    }

    /** Select vanilla W/A/D inputs in the camera's moving reference frame. */
    int direction(int tick, WardenStyle style, WardenStyle.Scene scene, float error, boolean wide,
                  int smoothness, double brakingDistance) {
        if (tick != lastDrive + 1) { lateral = 0; straightTicks = 0; }
        lastDrive = tick;
        double magnitude = Math.abs(error);
        double side = style.stride(scene, WardenStyle.Metric.STRAFE, 0);
        double turning = style.stride(scene, WardenStyle.Metric.MOVING_TURN, .5);
        if (wide && side >= .06 && magnitude < (side >= .2 ? 102 : 65)
                && magnitude > (lateral * error > 0 ? 19 : 27)) {
            lateral = Math.signum(error);
            straightTicks = 0;
            advancing = true;
            int key = error < 0 ? LEFT : RIGHT;
            return magnitude >= 69 ? key : key | FORWARD;
        }
        lateral = 0;
        boolean go = wide && magnitude < 31 && (turning > .55 || (scene == WardenStyle.Scene.CHEST && side >= .06));
        if (!go) go = walk(smoothness, wide, brakingDistance, error);
        advancing = go;
        straightTicks = go && magnitude < 7 ? Math.min(100, straightTicks + 1) : 0;
        return go ? FORWARD : 0;
    }

    static final int FORWARD = 1, LEFT = 2, RIGHT = 4;

    boolean runningJump(WardenStyle style) {
        int period = (int) Math.round(style.mean(WardenStyle.Scene.OPEN, WardenStyle.Metric.JUMP_PERIOD, -1));
        if (period < 9 || straightTicks < period) return false;
        straightTicks = 0;
        return true;
    }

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
