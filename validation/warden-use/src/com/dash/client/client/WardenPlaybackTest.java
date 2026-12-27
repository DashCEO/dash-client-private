package com.dash.client.client;

import java.util.Properties;
import static com.dash.client.client.WardenStyle.Scene.*;
import static com.dash.client.client.WardenStyle.Metric.*;

/** Offline controls and persistence checks. WardenPlaybackChecks covers client/server movement. */
public final class WardenPlaybackTest {
    static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    static WardenStyle example(boolean fastStart) {
        var style = new WardenStyle();
        var lesson = new WardenLesson(style);
        double[] turn = {1, 2, 3, 4, 5, 7, 8, 10};
        for (int i = 0; i < turn.length; i++) {
            lesson.record(OPEN, true, true, .27, turn[fastStart ? 7-i : i], i < 4 ? 1 : -1, 9, true, true, false);
        }
        lesson.clear();
        return style;
    }
    public static void main(String[] args) {
        var slow = example(false);
        var quick = example(true);
        check(slow.mean(OPEN, YAW, 0) == quick.mean(OPEN, YAW, 0), "equal mean");
        var a = new WardenMotion();
        var b = new WardenMotion();
        float left = 40, right = 40;
        for (int t = 1; t <= 4; t++) {
            a.follow(t, slow, OPEN, left, 0, 50);
            b.follow(t, quick, OPEN, right, 0, 50);
            left -= a.yawStep(); right -= b.yawStep();
        }
        check(left - right > 4 && a.pitchStep() > 0, "the path must depend on the demonstrated order");
        var props = new Properties();
        quick.write(props);
        var copy = WardenStyle.read(props).copy();
        var roundTrip = new Properties();
        copy.write(roundTrip);
        check(props.equals(roundTrip), "lossy turn storage");
        check(copy.sprints(OPEN) && !copy.sprints(PASSAGE) && copy.cruisingPitch(OPEN, 0) == 9, "sprint and tilt");
        for (int sign : new int[]{-1,1}) {
            int expected = sign < 0 ? WardenMotion.LEFT : WardenMotion.RIGHT;
            check(a.direction(10, copy, OPEN, sign * 48, true, 50, 5) == (expected | WardenMotion.FORWARD),
                    "diagonal");
            check(a.direction(11, copy, OPEN, sign * 80, true, 50, 5) == expected, "side key");
            check(a.direction(12, copy, PASSAGE, sign * 80, false, 50, 5) == 0, "unsafe strafe");
        }
        // A lesson can use A/D in open terrain and only W near a chest.
        // From rest, any deliberate preview angle must still allow a step.
        for (double side : new double[]{0, .05, .06, .21}) for (boolean wide : new boolean[]{false, true}) {
            var mixed = new WardenStyle();
            mixed.add(OPEN, STRAFE, .3);
            mixed.add(CHEST, STRAFE, side);
            mixed.add(CHEST, MOVING_TURN, 0);
            for (int angle = -180; angle <= 180; angle++) for (int part = 0; part <= 10; part++) {
                a.reset();
                float lead = WardenMotion.approachOffset(mixed, wide, angle, part / 10f);
                int input = a.direction(1, mixed, CHEST, -lead, wide, 100, .45);
                check((input & WardenMotion.FORWARD) != 0, "chest look-ahead stalled the approach");
                if (!wide || side < .06) check(input == WardenMotion.FORWARD, "narrow or untrained strafe");
            }
        }
        var lesson = new WardenLesson(copy);
        for (int i = 0; i < 32; i++) lesson.record(OPEN, true, true, .25, 3, 1, 14, false, true, i%13==0);
        check(copy.mean(OPEN, JUMP_PERIOD, 0)==13 && copy.preferredReach() < 0, "jump cadence, no speculative chest");
        lesson.confirmChest(-4, -3, 2.37, .68, 6);
        check(copy.dwellTicks()==6 && copy.preferredReach()==2.37 && copy.aimHeight()==.68,
                "reach, height, dwell");
        check(copy.turns(CHEST)!=null && copy.approachLead()>1, "pre-click gesture");
        check(quick.preferredReach() < 0 && quick.turns(CHEST)==null, "mutable copy leaked");
        props.setProperty("OPEN.CURVE_1", "1,3,40,NaN");
        try { WardenStyle.read(props); throw new AssertionError("accepted corrupt curve"); }
        catch (IllegalArgumentException expected) { }
        for (int start = -180; start <= 180; start++) for (int rate = 0; rate <= 20; rate++) {
            var test = new WardenStyle();
            test.add(CHEST, YAW, rate);
            test.add(CHEST, PITCH, rate);
            float x = start, y = -start;
            a.reset();
            for (int t=1; t<=95 && (x != 0 || y != 0); t++) {
                a.follow(t,test,CHEST,x,y,100);
                check(Math.abs(a.yawStep())<=Math.abs(x) && Math.abs(a.pitchStep())<=Math.abs(y),
                        "overshoot in fixed targets");
                x -= a.yawStep(); y -= a.pitchStep();
            }
            check(x==0 && y==0, "slow chest timeout "+start+" rate="+rate+" residual="+x+","+y);
        }
        System.out.println("WARDEN_PLAYBACK PASS order, signed tilt, serialization, strafe, jump, chest, 7581 turn limits");
    }
}
