package com.dash.client.client.core;

import com.dash.client.client.core.DashRotationController.Owner;
import net.minecraft.world.phys.AABB;

/** Pure checks against the production rotation classes on the mapped client classpath. */
public final class RotationMathTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.0001F;
    }

    private static void funTime() {
        var bounds = new AABB(-.3, 0, -.3, .3, 1.8, .3);
        check(RotationMath.clearance(bounds, bounds.move(.59, 0, .59)) == 0, "overlapping footprints");
        check(RotationMath.clearance(bounds, bounds.move(0, 0, -.60)) == 0, "touching footprints");
        check(near(RotationMath.clearance(bounds, bounds.move(0, 0, .90)), .5F), "clearance midpoint");
        check(near(RotationMath.clearance(bounds, bounds.move(-1.2, 0, 0)), 1F), "full clearance");
        check(RotationMath.funTime(0, 0, 179, 30, false, 0, 0, 16, 8) == null, "overlap yields");
        check(RotationMath.funTime(0, 0, 179, 30, true, 0, 1, 0, 0) == null, "rear target yields");
        check(RotationMath.funTime(0, 0, Float.NaN, 30, true, 0, 1, 0, 0) == null, "invalid goal");
        var after = RotationMath.funTime(0, 0, 175, 0, false, 0, 1, 0, 0);
        check(after.yaw() > 0 && after.yaw() <= 6, "stationary tracking resumes smoothly");
        var seam = RotationMath.funTime(179, -45, -179, 45, true, 179, 1, 0, 0);
        check(seam.yaw() > 179 && seam.yaw() <= 181, "short moving seam crossing");

        for (int sensitivity = 0; sensitivity <= 100; sensitivity++) {
            for (float start : new float[] {-359, -179, 0, 179, 359}) {
                for (int side : new int[] {-1, 1}) {
                    float yaw = start, pitch = -10, vy = 0, vp = 0, ry = 0, rp = 0;
                    RotationState state = new RotationState();
                    for (int tick = 0; tick < 180; tick++) {
                        state.begin();
                        state.select(false, true, false);
                        float heading = state.movementHeading(yaw, true);
                        check(heading == start, "moving heading drift");
                        // Alternate targets, close through contact, pass, and return on the other side.
                        float relative = side * (tick < 40 ? 70 : tick < 80 ? 20 : tick < 120 ? -175 : -72);
                        float goal = RotationMath.difference(0, start + relative);
                        float gap = RotationMath.clearance(bounds, bounds.move(0, 0, (90 - tick) * .05));
                        var req = RotationMath.funTime(yaw, pitch, goal, 60, true, heading, gap, vy, vp);
                        if (gap == 0 || Math.abs(relative) >= 90) {
                            check(req == null, "no turn on overlap or rear pass");
                            vy = vp = ry = rp = 0;
                        } else {
                            check(req != null, "lost normal tracking");
                            vy = req.yaw() - yaw;
                            vp = req.pitch() - pitch;
                            var step = RotationMath.step(yaw, pitch, req, sensitivity / 100.0,
                                    vy * ry > 0 ? ry : 0, vp * rp > 0 ? rp : 0);
                            check(Math.abs(step.yaw() - yaw) <= 4.001F, "per-tick yaw limit");
                            check(Math.abs(step.pitch() - pitch) <= 10.001F, "per-tick pitch limit");
                            yaw = step.yaw();
                            pitch = step.pitch();
                            ry = step.remainderYaw();
                            rp = step.remainderPitch();
                            if (tick == 20) check((yaw - start) * side > 8, "tracking while moving");
                        }
                        check(Math.abs(yaw - start) <= 12.001F, "cumulative heading limit");
                        state.end();
                    }
                    state.begin();
                    state.select(false, true, false);
                    check(state.movementHeading(yaw, false) == yaw, "movement release");
                    state.end();
                    state.begin();
                    state.select(false, true, false);
                    check(state.movementHeading(42, true) == 42, "new heading");
                    state.manualInput();
                    state.end();
                    state.begin();
                    state.select(false, true, false);
                    check(state.movementHeading(-73, true) == -73, "manual heading");
                    state.end();
                    state.disconnect();
                    state.begin();
                    state.select(false, true, false);
                    check(state.movementHeading(82, true) == 82, "new session heading");
                }
            }
        }
        System.out.println("PASS FunTime: 181800 simulated ticks, tracking, crossing, yaw budget and release");
    }

    public static void main(String[] args) {
        funTime();
        check(RotationMath.difference(179, -179) == 2, "forward seam");
        check(RotationMath.difference(-179, 179) == -2, "backward seam");
        check(RotationMath.difference(180, -180) == 0, "equivalent endpoints");
        check(RotationMath.difference(-720, 901) == -179, "multiple revolutions");
        check(Float.isFinite(RotationMath.difference(Float.MAX_VALUE, -Float.MAX_VALUE)), "overflow");
        for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            var good = new RotationRequest(1, 1, 1, 1);
            check(RotationMath.step(bad, 1, good, .5, 0, 0) == null, "bad origin yaw");
            check(RotationMath.step(1, bad, good, .5, 0, 0) == null, "bad origin pitch");
            check(RotationMath.step(1, 1, good, bad, 0, 0) == null, "bad sensitivity");
            check(RotationMath.step(1, 1, good, .5, 0, bad) == null, "bad remainder");
            for (var req : new RotationRequest[] {
                    new RotationRequest(bad, 1, 1, 1), new RotationRequest(1, bad, 1, 1),
                    new RotationRequest(1, 1, bad, 1), new RotationRequest(1, 1, 1, bad),
                    new RotationRequest(1, 1, -1, 0)}) {
                check(RotationMath.step(0, 0, req, .5, 0, 0) == null, "bad request");
            }
        }
        var seam = RotationMath.step(179, 89.985F, new RotationRequest(-179, 100, 2, 10), .5, 0, 0);
        check(near(seam.yaw(), 180.95F) && seam.pitch() <= 90, "continuous interpolation and sensitivity");
        var capped = RotationMath.step(0, -88, new RotationRequest(-156, -120, 1, 3), .5, 0, 0);
        check(Math.abs(capped.yaw()) <= 1 && capped.pitch() >= -90, "bound and clamp");
        for (int sensitivity = 0; sensitivity <= 100; sensitivity++) {
            for (int yaw = -360; yaw <= 360; yaw++) {
                var step = RotationMath.step(yaw, 57, new RotationRequest(-yaw, -130, 17, 12),
                        sensitivity / 100.0, 0, 0);
                check(Math.abs(step.yaw() - yaw) <= 17.001 && Math.abs(step.pitch() - 57) <= 12.001,
                        "quantized limit");
                check((step.yaw() - yaw) * RotationMath.difference(yaw, -yaw) >= 0, "shortest turn");
            }
        }
        RotationState state = new RotationState();
        for (int bits = 0; bits < 8; bits++) {
            state.begin();
            state.select((bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0);
            Owner expected = (bits & 1) != 0 ? Owner.TRIGGER_BOT : (bits & 2) != 0 ? Owner.KILL_AURA
                    : bits == 4 ? Owner.AIM_ASSIST : null;
            for (Owner owner : Owner.values()) check(state.accepts(owner) == (owner == expected), "priority");
            check(state.commit(expected) == (expected != null), "first commit");
            state.select(false, false, true);
            if (expected != null) {
                for (Owner owner : Owner.values()) check(!state.commit(owner), "second commit");
                check(state.applications() == 1, "one application");
            }
            state.end();
            check(!state.commit(expected), "closed tick");
        }
        state.manualInput();
        state.begin();
        state.select(true, true, true);
        check(!state.commit(Owner.TRIGGER_BOT), "mouse between ticks");
        state.end();
        state.begin();
        state.select(false, true, true);
        state.manualInput();
        check(!state.commit(Owner.KILL_AURA), "mouse inside tick");
        state.end();
        state.begin();
        state.select(false, false, true);
        check(state.commit(Owner.AIM_ASSIST), "next tick");
        state.disconnect();
        check(!state.manual() && state.applications() == 0 && !state.commit(Owner.AIM_ASSIST), "disconnect");
        System.out.println("PASS rotation math, 72821 bounded turns, ownership, mouse and lifecycle");
    }
}
