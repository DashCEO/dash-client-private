package com.dash.client.client.core;

import com.dash.client.client.core.DashRotationController.Owner;

/** Pure checks against the production rotation classes on the mapped client classpath. */
public final class RotationMathTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.0001F;
    }

    public static void main(String[] args) {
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
