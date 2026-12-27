package com.dash.client.client;

import static com.dash.client.client.WardenStyle.Metric.*;
import static com.dash.client.client.WardenStyle.Scene.*;

import com.dash.client.client.WardenStyle.Scene;

/** Only deltas and labels from the last two seconds. No level, coordinates or player references. */
final class WardenLesson {
    private record Sample(boolean walking, boolean grounded, double speed, double yaw, double pitch,
                          boolean side, boolean sprint) {}

    private final Sample[] recent = new Sample[40];
    private int cursor, size;
    private boolean walking;
    private double coast;
    private int brakingTicks;
    private Scene brakingScene;
    private double lastYaw;
    private int flatJumpAge = -1;
    private final Turn turn = new Turn();
    private final WardenStyle style;

    // Split a gesture on a reversal, a pause, or a change of terrain. Fold left and
    // right into the same progress curve, retaining signed vertical movement.
    private final class Turn {
        final double[] angles = new double[41], tilts = new double[41];
        Scene scene;
        int n;
        double sign;
        void accept(Scene context, double yaw, double pitch) {
            if (context != scene || yaw * sign <= 0 || n == 40 || Math.abs(yaw) < .2) finish();
            if (Math.abs(yaw) < .2) return;
            scene = context;
            sign = Math.signum(yaw);
            angles[n + 1] = angles[n] + Math.abs(yaw);
            tilts[n + 1] = tilts[n] + pitch;
            n++;
        }
        void finish() {
            if (n >= 2) style.recordTurn(scene, angles, tilts, n);
            n = 0;
        }
    }

    WardenLesson(WardenStyle style) { this.style = style; }

    void clear() {
        turn.finish();
        flatJumpAge = -1;
        cursor = size = brakingTicks = 0;
        walking = false;
        lastYaw = coast = 0;
    }

    void record(Scene scene, boolean input, boolean grounded, double speed, double yaw, double pitch) {
        record(scene, input, grounded, speed, yaw, pitch, Double.NaN, false, false, false);
    }

    void record(Scene scene, boolean input, boolean grounded, double speed, double yaw, double pitch,
                double look, boolean side, boolean sprint, boolean flatJump) {
        if (scene == null || !Double.isFinite(speed) || speed < 0 || speed > 1
                || !Double.isFinite(yaw) || !Double.isFinite(pitch)) {
            clear();
            return;
        }
        Sample sample = new Sample(input, grounded, speed, yaw, pitch, side, sprint);
        recent[cursor] = sample;
        cursor = (cursor + 1) % recent.length;
        size = Math.min(recent.length, size + 1);
        turn(scene, sample);
        turn.accept(scene, yaw, pitch);
        if (flatJumpAge >= 0 && ++flatJumpAge > 60) flatJumpAge = -1;
        if (flatJump && input && scene == OPEN) {
            if (flatJumpAge >= 9) style.add(OPEN, JUMP_PERIOD, flatJumpAge);
            flatJumpAge = 0;
        } else if (!input) flatJumpAge = -1;
        if (Math.abs(yaw) >= 2) style.add(scene, MOVING_TURN, input ? 1 : 0);
        if (input && grounded && speed > .01) {
            style.add(scene, WALK, speed);
            if (Double.isFinite(look)) {
                style.add(scene, SPRINT, sprint ? 1 : 0);
                style.add(scene, STRAFE, side ? 1 : 0);
                if (Math.abs(look) <= 65 && Math.abs(yaw) < 10) style.add(scene, VIEW, look + 90);
            }
            if (!walking) style.add(scene, START, Math.min(90, lastYaw + Math.abs(yaw)));
        }
        if (!input && grounded) {
            if (walking) {
                brakingScene = scene;
                brakingTicks = 1;
                coast = 0;
            }
            if (brakingTicks > 0) {
                coast += speed;
                if (speed < .015 || ++brakingTicks > 8) {
                    style.add(brakingScene, BRAKE, coast);
                    brakingTicks = 0;
                }
            }
        } else brakingTicks = 0;
        lastYaw = Math.abs(yaw);
        walking = input;
    }

    private void turn(Scene scene, Sample sample) {
        if (Math.abs(sample.yaw) > .05) style.add(scene, YAW, Math.abs(sample.yaw));
        if (Math.abs(sample.pitch) > .05) style.add(scene, PITCH, Math.abs(sample.pitch));
    }

    void jump(double distance) {
        if (distance > 0) style.add(STAIRS, JUMP, distance);
    }

    // Called just once when the pending click is confirmed. A chest opened from rest
    // without an approach must not supply a fabricated stopping distance.
    void confirmChest(double clickYaw, double clickPitch) {
        confirmChest(clickYaw, clickPitch, Double.NaN, Double.NaN, -1);
    }

    void confirmChest(double clickYaw, double clickPitch, double reach, double height, int dwell) {
        // Mouse input may land between the last client tick and the interaction.
        if (Math.abs(clickYaw) > .05) style.add(CHEST, YAW, Math.abs(clickYaw));
        if (Math.abs(clickPitch) > .05) style.add(CHEST, PITCH, Math.abs(clickPitch));
        if (reach > 0) style.add(CHEST, REACH, reach);
        style.add(CHEST, HIT_HEIGHT, height);
        style.add(CHEST, DWELL, dwell);
        boolean foundWalk = false;
        double glide = 0;
        int oldest = 0;
        for (int offset = 1; offset <= size; offset++) {
            Sample s = recent[Math.floorMod(cursor - offset, recent.length)];
            if (!foundWalk && s.walking && s.grounded && s.speed > .01) {
                if (offset > 1) style.add(CHEST, BRAKE, glide);
                foundWalk = true;
            }
            if (!foundWalk && s.grounded) glide += s.speed;
            if (foundWalk && !s.walking) break;
            oldest = offset;
            if (s.walking && s.grounded && s.speed > .01) style.add(CHEST, WALK, s.speed);
            if (s.walking) {
                style.add(CHEST, STRAFE, s.side ? 1 : 0);
                style.add(CHEST, SPRINT, s.sprint ? 1 : 0);
            }
            turn(CHEST, s);
        }
        turn.finish();
        int lead = 0;
        for (int offset = oldest; offset > 0; offset--) {
            Sample s = recent[Math.floorMod(cursor - offset, recent.length)];
            turn.accept(CHEST, s.yaw, s.pitch);
            if (offset <= 18 && s.walking && (Math.abs(s.pitch) > .65 || Math.abs(s.yaw) > 2))
                lead = Math.max(lead, offset);
        }
        turn.accept(CHEST, clickYaw, clickPitch);
        if (foundWalk && lead > 0) style.add(CHEST, LEAD, lead);
        clear();
    }
}
