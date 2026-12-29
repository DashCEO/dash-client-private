package com.dash.client.client.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SplittableRandom;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Exercises the production model, Minecraft geometry and controller quantization, with a virtual tick clock. */
public final class RwChecks {
    private static final Vec3 EYE = new Vec3(0, 1.62, 0);
    private static final RwRotation.Visibility OPEN = (e, p) -> true;
    private static final AABB BOX = new AABB(-.30, 0, 2.24, .30, 1.8, 2.84);
    private static final EnumSet<RwRotation.Phase> phases = EnumSet.noneOf(RwRotation.Phase.class);
    private static int checks;

    private static void check(boolean pass, String what) {
        checks++;
        if (!pass) throw new AssertionError(what);
    }

    public static void main(String[] args) throws IOException {
        Locale.setDefault(Locale.ROOT);
        caps();
        attention();
        motion();
        interpolation();
        motionGuard();
        safety();
        attemptQuotas();
        airSwings();
        variedBoxes();
        StringBuilder trace = new StringBuilder("moving,tick,yaw,pitch,change,limit,error,phase,zone,hold,focus,ray,ready,allowed\n");
        for (boolean moving : new boolean[]{false, true}) simulate(moving, trace);
        Files.writeString(Path.of("rw-trace.csv"), trace);
        check(phases.size() == 5, "phase coverage " + phases);
        System.out.println("RW CHECKS PASS checks=" + checks + " phases=" + phases);
    }

    private static void interpolation() {
        var center = BOX.getCenter();
        var future = new Vec3(.08, .04, -.04);
        for (int i = -200; i <= 200; ++i) {
            var offset = new Vec3(i * .01, -.04, -.04);
            var point = RwRotation.trackingPoint(BOX, center, future, offset);
            check(BOX.contains(point) && center.distanceTo(point) <= .250001, "interpolation bounds");
            if (offset.length() > 1.5) check(point.equals(center.add(future)), "ignore teleport");
        }
        check(RwRotation.trackingPoint(BOX, center, future, new Vec3(Double.NaN, 0, 0)).equals(center.add(future)),
                "ignore invalid interpolation");
    }

    private static void motionGuard() {
        Vec3 forward = new Vec3(0, 0, .38);
        RwMotion still = new RwMotion(), step = new RwMotion();
        for (int i = 0; i < 6; ++i) {
            Vec3 eye = EYE.add(0, Math.sin(i), .3 * i);
            still.sample(BOX.getCenter(), eye);
            step.sample(BOX.getCenter().add(0, 0, .3 * i), eye);
        }
        check(still.checkOffset(forward).equals(forward), "no lead from own movement");
        check(step.checkOffset(forward).z > forward.z && step.checkOffset(forward).y == 0,
                "world-space check while running together");
        check(step.checkOffset(Vec3.ZERO).z > 0, "between two interpolation cycles");
        check(step.checkOffset(forward.scale(-1)).equals(forward.scale(-1)), "opposite interpolation");
        check(step.checkOffset(forward.scale(10)).equals(Vec3.ZERO), "discard teleport");
        check(step.checkOffset(new Vec3(Double.NaN, 0, 0)).equals(Vec3.ZERO), "invalid estimate");
        for (int i = 0; i <= 120; i++) {
            Vec3 shift = step.checkOffset(forward.scale(.03 * i));
            check(shift.length() <= 1.500001, "motion horizon");
            for (int k = 0; k < 32; k++) {
                double angle = k * Math.PI / 16;
                AABB box = BOX.move(1.2 * Math.sin(angle), 0, 1.3 * Math.cos(angle));
                Vec3 eye = EYE.add(0, 1.24 * Math.sin(angle * 2), 0);
                Vec3 point = box.getCenter().add(.18, .75 * Math.cos(angle), -.12);
                Vec3 safe = RwRotation.sharedPoint(box, eye, point, point, shift);
                check(box.contains(safe), "moving aim escaped actual box");
            }
        }
        System.out.println("RW motion guard PASS parallel sprint, reversal, jump, stale position, hitbox bounds");
    }

    private static void caps() {
        SplittableRandom r = new SplittableRandom(37);
        for (int i = 0; i < 100000; ++i) {
            double gcd = DashRotationController.sensitivityStep((i % 101) / 100.);
            float yaw = (float) r.nextDouble(-180, 180);
            float pitch = (float) r.nextDouble(-180, 180);
            float start = (float) r.nextDouble(-90, 90);
            float limit = (float) (r.nextDouble(.78, 1) * (i % 2 == 0 ? 38 : 28));
            var q = DashRotationController.boundedStep(yaw, pitch, start, limit, gcd);
            check(Math.hypot(q.yaw(), q.pitch()) <= limit + 1e-5, "post-GCD magnitude");
            check(Math.abs(start + q.pitch()) <= 90.00001, "pitch");
            check(Math.abs(q.yaw() - Math.rint(q.yaw() / gcd) * gcd) < .000004, "yaw lattice");
            check(Math.abs(q.pitch() - Math.rint(q.pitch() / gcd) * gcd) < .000004, "pitch lattice");
        }
        var across = new RwRotation(12).plan(BOX.move(0, 0, -5.08), EYE, 179, 0, true, 3, 0, OPEN);
        check(Math.abs(across.yawDelta()) < 9, "yaw wrap");
        check(!RwRotation.valid(BOX, EYE, Float.NaN, 30, 3), "NaN");
        check(!RwRotation.valid(BOX, EYE, 0, Float.POSITIVE_INFINITY, 3), "Infinity");
        check(!RwRotation.valid(BOX, EYE, 0, 0, Double.NaN), "NaN reach");
        check(!RwRotation.valid(BOX, new Vec3(0, 0, Double.NaN), 0, 0, 3), "NaN eye");
        System.out.println("RW limits PASS 100000 vectors including sensitivity 0 and 1");
    }

    private static void attention() {
        RwPoints points = new RwPoints(new SplittableRandom(77));
        ArrayDeque<RwPoints.Point> history = new ArrayDeque<>();
        Set<Integer> ids = new HashSet<>();
        int total = 0, small = 0, large = 0, settling = 0, recovered = 0, recoverySteps = 0;
        double still = 0, moving = 0;
        int[][] intervals = new int[2][4];
        int lastChange = 0;
        for (int i = 0; i < 12000; i++) {
            RwPoints.Point before = points.current();
            Vec3 pt = points.choose(BOX, EYE, 0, 8, Vec3.ZERO, i < 6000 ? 0 : 1, i % 13 == 0, false, i * 50L, OPEN);
            check(pt != null && BOX.contains(pt), "anchor outside box");
            check(points.holdTime() >= 10 && points.holdTime() <= 150, "hold range");
            if (i < 6000) still += points.holdTime(); else moving += points.holdTime();
            var p = points.current();
            check(i * 50L - points.switchTime() <= 150, "stalled at " + i + " " + history);
            if (p == before) continue;
            if (i > 0) intervals[i < 6000 ? 0 : 1][i - lastChange]++;
            lastChange = i;
            ids.add(p.id());
            check(points.switchTime() == i * 50L, "clock");
            var h = List.copyOf(history);
            int n = h.size();
            if (n > 0) {
                double distance = p.distance(before);
                check(p.id() != before.id() && distance >= .052, "immediate duplicate");
                if (settling > 0) {
                    recoverySteps++;
                    if (distance <= .225) recovered++;
                    --settling;
                }
                total++;
                if (distance <= .225) small++;
                if (distance > .34) { large++; settling = 3; }
            }
            if (n >= 3) {
                check(!(p.id() == h.get(n - 2).id() && before.id() == h.get(n - 3).id()), "ABAB");
                check(!(p.zone() == h.get(n - 2).zone() && before.zone() == h.get(n - 3).zone()), "zone ABAB");
                check(!(p.zone() == before.zone() && p.zone() == h.get(n - 2).zone()), "zone monopoly");
                for (int j = 0; j + 2 < n; j++)
                    check(!(h.get(j).id() == h.get(n-2).id() && h.get(j+1).id() == before.id()
                            && h.get(j+2).id() == p.id()), "repeated sequence");
            }
            if (history.size() == 12) history.removeFirst();
            history.addLast(p);
        }
        check(ids.size() == 18 && points.generation() > 100, "coverage " + ids + " generation=" + points.generation());
        check(small > total * .6 && large > 0 && large < total / 8, "transition distribution");
        check(recovered >= .95 * recoverySteps, "post-large preference " + recovered + "/" + recoverySteps);
        check(still > 1.5 * moving, "motion-dependent holds");
        for (int i = 0; i < 2; ++i) {
            System.out.printf("RW real intervals %s 1/2/3 ticks=%d/%d/%d%n",
                    i == 0 ? "stable" : "fast", intervals[i][1], intervals[i][2], intervals[i][3]);
        }
        check(intervals[0][2] > 100 && intervals[0][3] > 100, "constant 3-tick cadence");
        check(intervals[1][1] > 100 && intervals[1][2] > 100, "constant fast cadence");
        check(points.choose(BOX, EYE, 0, 0, Vec3.ZERO, 1, true, false, 600000, (a,b) -> false) == null, "full occlusion");
        for (int t = 0; t < 250; ++t) {
            Vec3 visible = points.choose(BOX, EYE, 0, 0, Vec3.ZERO, .8, false, false,
                    600050 + t * 50L, (a,b) -> b.y > 1.22);
            check(visible == null || visible.y > 1.22, "occluded point");
        }
        System.out.printf("RW points PASS anchors=%d sets=%d changes=%d small=%d large=%d hold(still/fast)=%.1f/%.1fms%n",
                ids.size(), points.generation(), total, small, large, still / 6000, moving / 6000);
    }

    private static void motion() {
        RwMotion m = new RwMotion();
        for (int i = 0; i < 8; i++) m.sample(BOX.getCenter().add(.14*i,0,0), EYE.add(.14*i,0,0));
        check(m.velocity().length() < .00001, "observer motion cancellation");
        for (int i = 8; i < 22; i++) m.sample(BOX.getCenter().add(.24*i,0,0), EYE.add(.14*i,0,0));
        check(m.predict(0).x > .03 && m.predict(0).x <= .14, "stable lead");
        m.sample(BOX.getCenter().add(.24*20,0,0), EYE.add(.14*22,0,0));
        check(m.changedDirection() && m.predict(0).length() < .001, "reversal");
        check(m.predict(1).length() <= .14 && m.discontinuity(BOX.getCenter(), EYE), "lead cap and teleport");
        System.out.println("RW prediction PASS relative motion, reversal, teleport");
    }

    private static void safety() {
        var model = new RwRotation(114);
        // Aim right at the boundary. Rounding the last yaw increment outward must withhold the hit.
        double edge = Math.toDegrees(Math.atan2(.30, 2.24));
        float before = (float)(edge - .45);
        var q = DashRotationController.boundedStep(.43F, 0, 0, 38, DashRotationController.sensitivityStep(1));
        float after = before + q.yaw();
        check(BOX.clip(EYE, EYE.add(DashRotationController.directionVec(before + .43F, 0).scale(3))).isPresent(), "pre-GCD ray");
        check(BOX.clip(EYE, EYE.add(DashRotationController.directionVec(after, 0).scale(3))).isEmpty(), "post-GCD ray");
        for (int i = 0; i < 80; i++) {
            check(model.plan(BOX, EYE, before, 0, true, 3, i * 50L, OPEN) != null, "safety plan");
            model.applied(BOX, EYE, after, 0, DashRotationController.directionVec(after, 0), true, 3, OPEN);
            check(!model.canStrike(), "post-GCD miss allowed");
        }
        check(model.stale(5100, BOX, EYE) && model.stale(3900, BOX, EYE), "clock discontinuity");
        for (int i = 0; i < 20; ++i) {
            var step = model.plan(BOX, EYE, 0, 10, true, 1.95, 4000 + 50L*i, OPEN);
            check(step != null && step.maxChange() == 28, "out-of-range planning");
            model.applied(BOX, EYE, 0, 10, DashRotationController.directionVec(0, 10), true, 1.95, OPEN);
            check(!model.canStrike(), "out-of-range hit");
        }
        System.out.println("RW safety PASS GCD edge, time discontinuity, out-of-range");
    }

    private static void attemptQuotas() {
        for (int chance = 50; chance <= 100; chance++) {
            RwAttempts attempts = new RwAttempts(new SplittableRandom(503 + chance));
            RwAttempts reference = new RwAttempts(new SplittableRandom(503 + chance));
            for (int batch = 0; batch < 4; batch++) {
                int misses = 0;
                for (int n = 0; n < 100; n++) {
                    boolean miss = reference.nextMiss(chance);
                    // An obstruction or a wait for stable aim must never redraw the decision.
                    for (int retry = 0; retry <= (miss ? 31 : n % 5); retry++)
                        check(attempts.nextMiss(chance) == miss, "redrawn pending attempt");
                    if (miss) misses++;
                    attempts.performed();
                    attempts.performed(); // A duplicate completion cannot consume a second slot.
                    reference.performed();
                }
                check(misses == 100 - chance, "incorrect quota " + chance + " batch " + batch);
            }
        }
        RwAttempts attempts = new RwAttempts(new SplittableRandom(7));
        for (int i = 0; i < 100 && !attempts.nextMiss(50); i++) attempts.performed();
        check(attempts.nextMiss(50), "missing pending air swing");
        check(!attempts.nextMiss(100), "100% retained pending miss");
        attempts.performed();
        for (int i = 0; i < 25; i++) { attempts.nextMiss(90); attempts.performed(); }
        attempts.nextMiss(90);
        attempts.reset();
        int count = 0;
        for (int i = 0; i < 100; i++) {
            if (attempts.nextMiss(90)) count++;
            attempts.performed();
        }
        check(count == 10, "incomplete batch survived reset");
        for (int invalid : new int[]{49, 101}) {
            try {
                attempts.nextMiss(invalid);
                throw new AssertionError("accepted hit chance " + invalid);
            } catch (IllegalArgumentException expected) { /* Out of slider range. */ }
        }
        System.out.println("RW quotas PASS 50..100%, 204 batches, blocked retries, reset and 100% cancellation");
    }

    private static void airSwings() {
        RwRotation overlap = new RwRotation(82);
        check(overlap.plan(BOX.move(0, 0, -2.54), EYE, 0, 0, true, 3, 0, OPEN, true) == null
                && !overlap.canSwingAtAir() && !overlap.canStrike(), "no free edge when inside box");
        RwRotation obstructed = new RwRotation(83);
        for (int i = 0; i < 6; i++) {
            check(obstructed.plan(BOX, EYE, 0, 0, true, 3, 50L * i, OPEN, true) != null, "air intent");
            // Simulate the final ray still being inside the target even though the goal is outside.
            obstructed.applied(BOX, EYE, 0, 0, DashRotationController.directionVec(0, 0), true, 3, OPEN);
            check(!obstructed.canStrike() && !obstructed.canSwingAtAir(), "intended miss became a hit");
        }
        check(obstructed.plan(BOX, EYE, 0, 0, true, 3, 300, (a,b) -> false, true) == null
                && !obstructed.canSwingAtAir(), "attempted miss under cover");
        int cases = 0;
        for (boolean moving : new boolean[]{false, true})
            for (double distance : new double[]{.85, 2.48})
                for (int angle : new int[]{0, 45, 90, 135, 179, -135, -90, -45})
                    for (double sensitivity : new double[]{0, .5, 1}) {
                        verifyApproach(moving, distance, angle, sensitivity, ++cases);
                    }
        System.out.println("RW air swings PASS " + cases
                + " stationary/moving approaches including diagonals, close range, wrap and blocked retry");
    }

    private static void verifyApproach(boolean moving, double distance, int angle, double sensitivity, int seed) {
        RwRotation model = new RwRotation(113L + seed);
        double gcd = DashRotationController.sensitivityStep(sensitivity);
        double bearing = Math.toRadians(angle);
        float yaw = angle + 65, pitch = -20;
        int completed = 0, blocked = 0, side = 0;
        double firstStep = 0, peak = 0;
        // Acquire the target, try a miss with a blocked path on both sides, then return to a real hit.
        for (int tick = 0; tick < 140; tick++) {
            double strafe = moving ? .22 * Math.sin(tick * .16) : 0;
            AABB box = BOX.move(-distance * Math.sin(bearing) + strafe * Math.cos(bearing),
                    0, distance * Math.cos(bearing) - 2.54 + strafe * Math.sin(bearing));
            boolean miss = completed == 1;
            var step = model.plan(box, EYE, yaw, pitch, true, 3, tick * 50L, OPEN, miss);
            check(step != null && !model.canStrike() && !model.canSwingAtAir(), "stale post-step permission");
            var delta = DashRotationController.boundedStep(step.yawDelta(), step.pitchDelta(), pitch, step.limit(), gcd);
            double change = Math.hypot(delta.yaw(), delta.pitch());
            check(change <= step.limit() + 1e-5 && step.limit() <= 38, "air transition exceeded cap");
            if (tick == 0) firstStep = change;
            if (completed == 0) peak = Math.max(peak, change);
            yaw += delta.yaw();
            pitch += delta.pitch();
            Vec3 ray = DashRotationController.directionVec(yaw, pitch);
            model.applied(box, EYE, yaw, pitch, ray, true, 3, OPEN);
            boolean inside = box.clip(EYE, EYE.add(ray.scale(3))).isPresent();
            check(!model.canStrike() || (!miss && inside), "false hit during miss transition");
            check(!model.canSwingAtAir() || (miss && !inside), "air swing intersected target after GCD");
            if (!model.canStrike() && !model.canSwingAtAir()) continue;
            check(change < 18, "large unsettled step authorized");
            if (miss) {
                float centerYaw = DashRotationController.anglesTo(EYE, box.getCenter())[0];
                int currentSide = Mth.wrapDegrees(yaw - centerYaw) < 0 ? -1 : 1;
                if (blocked == 0) side = currentSide;
                else check(currentSide == (blocked < 3 ? -side : side), "changed edge while obstructed or ignored reopened lane");
                if (blocked < 5) {
                    boolean alternateFree = blocked == 0 || blocked == 2;
                    model.blockedMiss(box, EYE, (from, to) -> alternateFree);
                    check(!model.canSwingAtAir() && !model.canStrike(), "blocked action still allowed");
                    blocked++;
                    continue;
                }
            }
            if (++completed == 3) break;
        }
        check(completed == 3 && blocked == 5, "stalled hit/miss/hit sequence, seed " + seed);
        check(firstStep < 20 && peak > firstStep, "no acceleration on approach, seed " + seed);
    }

    private static void variedBoxes() {
        int tested = 0, actual = 0;
        for (int seed = 1; seed <= 25; ++seed) {
            RwRotation model = new RwRotation(seed);
            double gcd = DashRotationController.sensitivityStep((seed % 5) / 4.);
            float yaw = 179, pitch = seed % 2 == 0 ? -89.8F : 89.8F;
            for (int i = 0; i < 500; ++i) {
                double w = switch (i / 100) { case 0 -> .24; case 1 -> .6; case 2 -> .98; default -> .48; };
                double h = switch (i / 100) { case 0 -> .28; case 1 -> 1.48; case 2 -> 2.5; default -> 1.8; };
                double angle = i * .054 + Math.PI;
                Vec3 center = new Vec3(Math.sin(angle) * 2.21, 1.1 + .82 * Math.sin(i * .115), Math.cos(angle) * 2.21);
                AABB box = new AABB(center.x - w / 2, center.y - h / 2, center.z - w / 2,
                        center.x + w / 2, center.y + h / 2, center.z + w / 2);
                boolean blocked = i >= 304 && i <= 357;
                RwRotation.Visibility clear = (a,b) -> !blocked;
                var step = model.plan(box, EYE, yaw, pitch, true, 3, i * 50L, clear);
                if (blocked) {
                    check(step == null && !model.canStrike(), "stale attack under cover");
                    continue;
                }
                check(step != null && box.contains(model.desiredPoint()), "box change");
                var q = DashRotationController.boundedStep(step.yawDelta(), step.pitchDelta(), pitch, step.limit(), gcd);
                yaw += q.yaw(); pitch += q.pitch();
                Vec3 dir = DashRotationController.directionVec(yaw, pitch);
                model.applied(box, EYE, yaw, pitch, dir, true, 3, clear);
                check(Float.isFinite(yaw) && Float.isFinite(pitch) && Math.abs(pitch) <= 90, "nonfinite pose");
                if (model.canStrike()) {
                    check(box.clip(EYE, EYE.add(dir.scale(3))).isPresent(), "false hit on changing box");
                    actual++;
                }
                ++tested;
            }
        }
        check(actual > tested * .4, "insufficient moving target samples");
        System.out.println("RW box shapes PASS visible=" + tested + " permitted=" + actual
                + " fullyBlocked=" + (12500 - tested) + " invalid=0");
    }

    private static void simulate(boolean moving, StringBuilder trace) {
        int inside = 0, valid = 0, attempted = 0, worstLock = 0, total = 0;
        double maxStep = 0, sumError = 0, maxDrop = 0;
        Set<Double> delays = new HashSet<>();
        for (int seed = 0; seed < 60; ++seed) {
            RwRotation model = new RwRotation(91L + seed);
            float yaw = seed % 2 == 0 ? 157 : -124, pitch = seed % 3 == 0 ? -54 : 18;
            double gcd = DashRotationController.sensitivityStep((seed % 6) * .2);
            double focus = .5, oldCap = 0;
            int first = -1;
            for (int i = 0; i < 360; ++i) {
                double x = moving ? .96 * (Math.abs((i % 24) - 12) / 6. - 1) : 0;
                Vec3 eye = moving ? EYE.add(Math.sin(i * .13) * .16, 0, 0) : EYE;
                AABB box = BOX.move(x, 0, 0);
                boolean ready = i < 18 || i % 13 < 5;
                var step = model.plan(box, eye, yaw, pitch, ready, 3, i * 50L, OPEN);
                check(step != null && box.contains(model.desiredPoint()), "invalid intent");
                phases.add(model.phase());
                if (model.reactionDelay() > 0) delays.add(model.reactionDelay());
                double cap = step.limit();
                check(step.smoothFactor() >= .78 && step.smoothFactor() <= 1, "smoothing");
                check(ready ? cap >= 29.999 && cap <= 38 : cap <= 28, "cap");
                if (ready && oldCap > 0) maxDrop = Math.max(maxDrop, oldCap - cap);
                oldCap = ready ? cap : 0;
                var delta = DashRotationController.boundedStep(step.yawDelta(), step.pitchDelta(), pitch, step.limit(), gcd);
                double actual = Math.hypot(delta.yaw(), delta.pitch());
                check(actual <= cap + .00001, "excess step");
                maxStep = Math.max(actual, maxStep);
                yaw += delta.yaw(); pitch += delta.pitch();
                Vec3 ray = DashRotationController.directionVec(yaw, pitch);
                model.applied(box, eye, yaw, pitch, ray, ready, 3, OPEN);
                boolean intersects = box.clip(eye, eye.add(ray.scale(3))).isPresent();
                if (seed == 2 && i < 120) {
                    trace.append(String.format(Locale.ROOT,
                            "%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%s,%.3f,%.4f,%d,%d,%d%n",
                            moving ? 1 : 0, i, yaw, pitch, actual, cap, model.aimError(), model.phase(),
                            model.points().current().zone(), model.points().holdTime(), model.focusDistance(),
                            intersects ? 1 : 0, ready ? 1 : 0, model.canStrike() ? 1 : 0));
                }
                check(!model.canStrike() || (ready && intersects), "invalid attack");
                check(model.rotateVector().yaw() == yaw && model.rotateVector().pitch() == pitch, "feedback angles");
                check(model.focusDistance() >= .1 && model.focusDistance() <= 1.5
                        && Math.abs(model.focusDistance() - focus) <= .05501, "focus");
                focus = model.focusDistance();
                if (model.canStrike() && first < 0) first = i;
                if (i < 18) continue;
                total++;
                if (intersects) inside++;
                if (ready) attempted++;
                if (model.canStrike()) valid++;
                sumError += model.aimError();
            }
            check(first >= 0 && first < 25, "no lock, seed " + seed + " first=" + first);
            worstLock = Math.max(worstLock, first);
        }
        System.out.printf("RW %s ticks=%d rayHits=%d approved=%d/%d maxActual=%.3f maxCapDrop=%.3f meanError=%.3f worstLock=%d delays=%d%n",
                moving ? "moving" : "stationary", total, inside, valid, attempted, maxStep, maxDrop,
                sumError / total, worstLock, delays.size());
        check(inside > total * (moving ? .70 : .93) && valid > attempted * (moving ? .35 : .80), "insufficient tracking");
        check(maxDrop < 1.421 && maxStep >= 30 && maxStep <= 38.00001, "adaptive cap");
        check(moving ? delays.size() > 8 : delays.isEmpty(), "reaction on direction changes");
    }
}
