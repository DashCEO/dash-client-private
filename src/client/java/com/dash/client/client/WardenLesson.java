package com.dash.client.client;

import static com.dash.client.client.WardenStyle.Metric.*;
import static com.dash.client.client.WardenStyle.Scene.*;

import com.dash.client.client.WardenStyle.Scene;

/** Only deltas and labels from the last two seconds. No level, coordinates or player references. */
final class WardenLesson {
    private record Sample(Scene terrain, boolean walking, boolean grounded,
                          double speed, double yaw, double pitch) {}

    private final Sample[] recent = new Sample[40];
    private int cursor, size;
    private boolean walking;
    private double coast;
    private int brakingTicks;
    private Scene brakingScene;
    private double lastYaw;
    private final WardenStyle style;

    WardenLesson(WardenStyle style) { this.style = style; }

    void clear() {
        cursor = size = brakingTicks = 0;
        walking = false;
        lastYaw = coast = 0;
    }

    void record(Scene scene, boolean input, boolean grounded, double speed, double yaw, double pitch) {
        if (scene == null || !Double.isFinite(speed) || speed < 0 || speed > 1
                || !Double.isFinite(yaw) || !Double.isFinite(pitch)) {
            clear();
            return;
        }
        Sample sample = new Sample(scene, input, grounded, speed, Math.abs(yaw), Math.abs(pitch));
        recent[cursor] = sample;
        cursor = (cursor + 1) % recent.length;
        size = Math.min(recent.length, size + 1);
        turn(scene, sample);
        if (input && grounded && speed > .01) {
            style.add(scene, WALK, speed);
            if (!walking) style.add(scene, START, Math.min(90, lastYaw + sample.yaw));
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
        lastYaw = sample.yaw;
        walking = input;
    }

    private void turn(Scene scene, Sample sample) {
        if (sample.yaw > .05) style.add(scene, YAW, sample.yaw);
        if (sample.pitch > .05) style.add(scene, PITCH, sample.pitch);
    }

    void jump(double distance) {
        if (distance > 0) style.add(STAIRS, JUMP, distance);
    }

    // Called just once when the pending click is confirmed. A chest opened from rest
    // without an approach must not supply a fabricated stopping distance.
    void confirmChest(double clickYaw, double clickPitch) {
        // Mouse input may land between the last client tick and the interaction.
        if (clickYaw > .05) style.add(CHEST, YAW, clickYaw);
        if (clickPitch > .05) style.add(CHEST, PITCH, clickPitch);
        boolean foundWalk = false;
        double glide = 0;
        for (int offset = 1; offset <= size; offset++) {
            Sample s = recent[Math.floorMod(cursor - offset, recent.length)];
            if (!foundWalk && s.walking && s.grounded && s.speed > .01) {
                if (offset > 1) style.add(CHEST, BRAKE, glide);
                foundWalk = true;
            }
            if (!foundWalk && s.grounded) glide += s.speed;
            if (foundWalk && !s.walking) break;
            if (s.walking && s.grounded && s.speed > .01) style.add(CHEST, WALK, s.speed);
            turn(CHEST, s);
        }
        clear();
    }
}
