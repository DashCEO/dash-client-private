package com.dash.client.client;

import static com.dash.client.client.WardenStyle.Metric.*;
import static com.dash.client.client.WardenStyle.Scene.*;
import java.util.Properties;

public final class WardenLessonTest {
    public static void main(String[] args) {
        var style = new WardenStyle();
        var lesson = new WardenLesson(style);
        check(style.empty() && style.jumpDistanceSquared() == 2.7
                && style.stopRadiusSquared(CHEST) == .15, "untrained defaults");
        check(style.camera(OPEN, YAW, 37) == 37 && style.movement(STAIRS, 29) == 29, "manual fallback");
        for (int i = 0; i < 5; i++) lesson.record(OPEN, true, true, .28, 18, 1);
        lesson.clear();
        for (int i = 0; i < 5; i++) lesson.record(PASSAGE, true, true, .14, -4, 2);
        check(style.camera(OPEN, YAW, 55) < style.camera(PASSAGE, YAW, 55), "contextual turn rates");
        check(style.movement(OPEN, 55) < style.movement(PASSAGE, 55), "contextual walking");
        check(style.camera(CHEST, YAW, 47) == 47 && style.movement(CHEST, 77) == 77,
                "no cross-context replacement");
        lesson.record(PASSAGE, false, true, .12, 1, 0);
        lesson.record(PASSAGE, false, true, .04, 0, 0);
        lesson.record(PASSAGE, false, true, .01, 0, 0);
        check(style.count(CHEST, BRAKE) == 0 && style.count(PASSAGE, BRAKE) == 1, "no chest on braking");
        lesson.confirmChest(3, 15);
        check(style.count(CHEST, BRAKE) == 1 && Math.abs(style.mean(CHEST, BRAKE, 0) - .17) < .0001,
                "confirmed coasting distance");
        check(style.stopRadiusSquared(CHEST) < .15 && style.camera(CHEST, PITCH, 40) != 40,
                "braking and last mouse adjustment used");
        lesson.confirmChest(0, 0);
        check(style.count(CHEST, BRAKE) == 1, "consume once");
        lesson.record(OPEN, true, true, .15, 2, 0);
        for (int i = 0; i < 45; i++) lesson.record(OPEN, false, true, 0, 0, 0);
        lesson.confirmChest(0, 0);
        check(style.count(CHEST, BRAKE) == 1, "expired approach");
        lesson.jump(0);
        check(style.count(STAIRS, JUMP) == 0, "ordinary steps are not jumps");
        lesson.jump(1.1);
        check(Math.abs(style.jumpDistanceSquared() - 1.21) < .0001, "jump timing");
        int before = style.count(OPEN, YAW);
        lesson.record(OPEN, true, true, .2, Double.NaN, 1);
        lesson.record(OPEN, true, true, Double.POSITIVE_INFINITY, 2, 1);
        check(style.count(OPEN, YAW) == before, "invalid input");
        Properties fields = new Properties();
        style.write(fields);
        var restored = WardenStyle.read(fields);
        check(restored.samples() == style.samples() && restored.mean(PASSAGE, YAW, 0) == style.mean(PASSAGE, YAW, 0),
                "aggregate round trip");
        for (String data : new String[] {"3,NaN", "1,Infinity", "0,2", "1,181", "-1,0", "bad"}) {
            fields.setProperty("OPEN.YAW", data);
            try {
                WardenStyle.read(fields);
                throw new AssertionError("accepted damaged field " + data);
            } catch (IllegalArgumentException expected) { }
        }
        System.out.println("WARDEN_LESSON PASS contexts, fallback, approach, expiry, jump, invalid data");
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
