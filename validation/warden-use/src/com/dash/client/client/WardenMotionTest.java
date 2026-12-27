package com.dash.client.client;

/** Standalone arithmetic checks. The companion WardenUseSmoke exercises Fabric's hooks in-game. */
public final class WardenMotionTest {
    public static void main(String[] args) {
        WardenMotion motion = new WardenMotion();
        motion.turn(1, 160, 55, false, 0);
        check(motion.yawStep() == 35 && motion.pitchStep() == 0, "Original walking rotation");
        motion.turn(2, -140, -90, true, 0);
        check(motion.yawStep() == -30 && motion.pitchStep() == -25, "Original chest rotation");
        motion.turn(3, 2, 0, false, 100);
        check(motion.yawStep() > 0 && motion.yawStep() < 2, "Wrapped yaw near 180 degrees");
        check(motion.cameraOffset(3, .5f, true) == motion.yawStep() / 2, "Frame interpolation");
        check(motion.cameraOffset(4, 0, true) == 0, "Previous tick does not linger");
        motion.reset();
        motion.turn(1, Float.NaN, Float.POSITIVE_INFINITY, true, 50);
        check(motion.yawStep() == 0 && motion.pitchStep() == 0, "Invalid angles");
        float previousTurn = Float.POSITIVE_INFINITY;
        int slowestTurn = 0;
        for (int pct = 0; pct <= 100; pct++) {
            motion.reset();
            check(motion.walk(pct, true, Double.POSITIVE_INFINITY, 0), "Walk on a clear straight");
            check(motion.walk(pct, true, Double.POSITIVE_INFINITY, 32), "No repeated W taps on straight segments");
            boolean bend = motion.walk(pct, true, .42, 30);
            check(bend == (pct < 50), "Approach bends with a narrower tolerance");
            check(motion.walk(pct, false, .42, 30), "No attenuation on jumps or drops");
            motion.release();
            check(motion.walk(pct, true, 2, 26) == (pct < 50), "Starting tolerance after release");
            check(!motion.walk(pct, true, 1, Float.NaN), "Reject non-finite direction");
            motion.turn(100, 180, 0, false, pct);
            check(motion.yawStep() > 0 && motion.yawStep() <= previousTurn, "Camera slider direction");
            previousTurn = motion.yawStep();
            motion.turn(101, -30, 0, false, pct);
            check(motion.yawStep() < 0, "No residual turn in opposite direction");
            for (int sign : new int[]{-1, 1}) {
                motion.reset();
                float yaw = sign * 180, pitch = -sign * 180;
                int tick = 0;
                while (tick < 80 && (Math.abs(yaw) > .001 || Math.abs(pitch) > .001)) {
                    motion.turn(++tick, yaw, pitch, true, pct);
                    check(Math.abs(motion.yawStep()) <= Math.abs(yaw) && Math.abs(motion.pitchStep()) <= Math.abs(pitch),
                            "No overshoot");
                    yaw -= motion.yawStep();
                    pitch -= motion.pitchStep();
                }
                check(tick < 80, "Must settle before chest timeout");
                slowestTurn = Math.max(tick, slowestTurn);
                motion.reset();
                check(motion.cameraOffset(tick, 0, true) == 0 && motion.cameraOffset(tick, 0, false) == 0,
                        "Reset clears both axes");
            }
        }
        System.out.println("WARDEN_MOTION PASS 0-100% · full reversal settled within " + slowestTurn + " ticks");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
