package com.dash.client.client.core;

import java.util.SplittableRandom;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Per-target state of DashRotationController's RW mode. No player writes, attack dispatch,
 * movement changes or packet hooks here. One plan and one feedback sample per player tick.
 */
final class RwRotation {
    enum Phase { TRACKING, STABILIZING, ATTACKING, CORRECTING, RECOVERING }
    @FunctionalInterface interface Visibility { boolean clear(Vec3 eye, Vec3 point); }
    record Angles(float yaw, float pitch) {}
    record Step(float yawDelta, float pitchDelta, float maxChange, float smoothFactor) {
        float limit() { return maxChange * smoothFactor; }
    }

    private static final double BASE_YAW_SPEED = 52, BASE_PITCH_SPEED = 44;
    private final RwMotion motion = new RwMotion();
    private final SplittableRandom random;
    private final RwPoints points;
    private Phase phase = Phase.TRACKING;
    private Angles rotateVector;
    private Vec3 desiredPoint;
    private AABB motionCheck;
    private double motionMargin;
    private float targetYaw, targetPitch;
    private double yawVelocity, pitchVelocity, yawAcceleration, pitchAcceleration;
    private double angularSpeed = 31, targetAngularSpeed = 31, aimError;
    private double microYaw, microPitch, microYawTarget, microPitchTarget, microYawSpeed, microPitchSpeed;
    private double desiredFocusDistance = .5, focusTarget = .5;
    private double reactionDelay, overshoot;
    private long reactionStarted, lastLargeCorrection = Long.MIN_VALUE, lastUpdate;
    private int settled, switchesUntilFocus;
    private boolean allowed, prepared, initialized;
    private boolean aimingAtAir;
    private int missSide;
    private double previousError;
    private float startYaw, startPitch;

    RwRotation(long seed) {
        random = new SplittableRandom(seed);
        points = new RwPoints(random.split());
    }

    boolean stale(long now, AABB box, Vec3 eye) {
        return initialized && (now < lastUpdate || now - lastUpdate > 350 || motion.discontinuity(box.getCenter(), eye));
    }

    static boolean valid(AABB box, Vec3 eye, float yaw, float pitch, double reach) {
        return Float.isFinite(yaw) && Float.isFinite(pitch) && Math.abs(pitch) <= 90
                && Double.isFinite(reach) && reach > 0 && finite(eye) && finite(box.getCenter())
                && box.getXsize() > 0 && box.getYsize() > 0 && box.getZsize() > 0;
    }

    private static boolean finite(Vec3 v) {
        return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }

    Step plan(AABB box, Vec3 eye, float yaw, float pitch, boolean ready, double reach,
              long now, Visibility visible) {
        return plan(box, eye, yaw, pitch, ready, reach, now, visible, false);
    }

    Step plan(AABB box, Vec3 eye, float yaw, float pitch, boolean ready, double reach,
              long now, Visibility visible, boolean airSwing) {
        return plan(box, eye, yaw, pitch, ready, reach, now, visible, airSwing, Vec3.ZERO);
    }

    Step plan(AABB box, Vec3 eye, float yaw, float pitch, boolean ready, double reach,
              long now, Visibility visible, boolean airSwing, Vec3 interpolation) {
        prepared = allowed = false;
        if (!valid(box, eye, yaw, pitch, reach) || stale(now, box, eye)) return null;
        initialized = true;
        lastUpdate = now;
        startYaw = yaw;
        startPitch = pitch;
        Vec3 center = box.getCenter();
        motion.sample(center, eye);
        double distance = center.distanceTo(eye);
        boolean attack = ready && box.distanceToSqr(eye) <= reach * reach;
        if (aimingAtAir != (attack && airSwing)) {
            aimingAtAir = attack && airSwing;
            settled = missSide = 0;
        }
        RwPoints.Point old = points.current();
        Vec3 point = points.choose(box, eye, yaw, pitch, motion.velocity(), motion.motion(), attack,
                phase == Phase.CORRECTING || phase == Phase.RECOVERING, now, visible);
        if (point == null) {
            settled = 0;
            yawVelocity = pitchVelocity = 0;
            return null;
        }
        if (old != points.current()) changeIntent(attack);
        updateFocus();
        Vec3 current = DashRotationController.directionVec(yaw, pitch);
        double trackingLength = distance + box.getSize() * 2;
        boolean inside = intersects(box, eye, current, trackingLength);
        if (motion.changedDirection()) {
            // Apply the lag to prediction on the reversal sample itself, not one tick later.
            double separation = Math.toDegrees(Math.acos(Mth.clamp(current.dot(point.subtract(eye).normalize()), -1, 1)));
            reactionDelay = Mth.clamp(79 + 17 * motion.motion() - 1.8 * separation
                    - (attack ? 22 : 0) - (inside ? 0 : 24), 10, 102);
            reactionStarted = now;
        }
        double lag = reaction(now, attack);
        Vec3 projected = trackingPoint(box, point, motion.predict(lag), interpolation);
        Vec3 shift = motion.checkOffset(interpolation);
        motionCheck = null;
        if (!aimingAtAir && shift.lengthSqr() > .0064) {
            Vec3 relative = center.subtract(eye);
            boolean receding = shift.dot(relative) > .70 * shift.length() * relative.horizontalDistance();
            // Keep clearance on the moving edge, especially for a lateral crossing.
            // This only tightens the extra test. The vanilla hitbox is never changed.
            double pad = Math.min(receding ? .025 : .085, Math.min(box.getXsize(), box.getZsize()) * .15);
            motionCheck = box.move(shift).deflate(pad, 0, pad);
            motionMargin = Math.min(receding && eye.y > box.maxY ? .16 : .08, shift.lengthSqr() * .20);
            projected = sharedPoint(box, eye, projected, point, shift);
        }
        desiredPoint = projected.distanceToSqr(point) > 1.0e-8 && visible.clear(eye, projected) ? projected : point;
        if (aimingAtAir) {
            desiredPoint = outsideEdge(box, eye, yaw, false);
            if (desiredPoint == null) {
                settled = 0;
                yawVelocity = pitchVelocity = 0;
                return null;
            }
        }
        float[] angles = DashRotationController.anglesTo(eye, desiredPoint);
        targetYaw = desiredPoint.subtract(eye).horizontalDistanceSqr() < 1e-10 ? yaw : angles[0];
        targetPitch = angles[1];
        double yawDelta = Mth.wrapDegrees(targetYaw - yaw), pitchDelta = targetPitch - pitch;
        aimError = Math.hypot(yawDelta, pitchDelta);

        double inset = Math.min(.065, Math.min(box.getXsize(), Math.min(box.getYsize(), box.getZsize())) * .15);
        boolean nearEdge = inside && !intersects(box.deflate(inset), eye, current, trackingLength);
        boolean slipping = inside && !intersects(box.move(motion.velocity().scale(.6)), eye, current, trackingLength);
        boolean risk = !inside || nearEdge || slipping
                || motionCheck != null && !intersects(motionCheck, eye, current, reach - motionMargin);
        choosePhase(now, attack, inside, risk);
        adaptSpeed(inside, nearEdge, slipping);
        float maxChange = attack ? 38 : 28;
        float smoothFactor = (float) Mth.clamp(angularSpeed / 38, .78, 1);
        updateMicro();
        double urgency = switch (phase) {
            case CORRECTING -> 1.0;
            case RECOVERING -> .38;
            case STABILIZING -> .26;
            case ATTACKING -> .39;
            case TRACKING -> .12;
        };
        urgency = Math.min(1, urgency + .33 * motion.motion());
        double gain = (.49 + .32 * urgency + (attack ? .10 : 0)) * (1 - .53 * lag);
        double yawGoal = Mth.clamp((yawDelta + microYaw) * gain, -BASE_YAW_SPEED, BASE_YAW_SPEED);
        double pitchGoal = Mth.clamp((pitchDelta + microPitch) * gain * .81, -BASE_PITCH_SPEED, BASE_PITCH_SPEED);
        double acceleration = 6.8 + 5 * urgency + (attack ? 2.8 : 0);
        yawAcceleration = approachAcceleration(yawVelocity, yawGoal, acceleration, .78);
        pitchAcceleration = approachAcceleration(pitchVelocity, pitchGoal, acceleration * .71, .64);
        double y = yawVelocity + yawAcceleration, p = pitchVelocity + pitchAcceleration;

        // Brake before passing a point. A small residual overrun is allowed only in safe tracking.
        double over = phase == Phase.TRACKING && !risk && !attack ? overshoot : 0;
        y = brake(y, yawDelta, over, .17);
        p = brake(p, pitchDelta, over * .55, .105);
        if (risk) {
            double correction = (attack ? .82 : .62) * (1 - .36 * lag);
            y = correct(y, yawDelta, correction, yawVelocity, acceleration);
            p = correct(p, pitchDelta, correction * .86, pitchVelocity, acceleration * .71);
        }
        // Begin braking while there is still room to decelerate over the next few updates.
        y = stopLimited(y, yawDelta, acceleration, over + .17);
        p = stopLimited(p, pitchDelta, acceleration * .71, over * .55 + .105);
        double scale = smoothFactor * Math.min(1, maxChange / Math.max(1e-9, Math.hypot(y, p)));
        if (attack && !aimingAtAir && inside && !intersects(box, eye, directionAfter(y, p, scale), reach)
                && intersects(box, eye, current, reach)) {
            // Shorten a potentially unsafe step along its own arc; never snap to the centre.
            double low = 0, high = scale;
            for (int i = 0; i < 5; ++i) {
                double mid = (low + high) * .5;
                if (intersects(box, eye, directionAfter(y, p, mid), reach)) low = mid;
                else high = mid;
            }
            scale = low;
        }
        previousError = aimError;
        prepared = true;
        return new Step((float) (y * scale), (float) (p * scale), maxChange, smoothFactor);
    }

    // Use the angular silhouette of the complete box. A lateral offset from its centre
    // alone can still clip a corner on diagonal approaches. Keep the side for this attempt.
    private Vec3 outsideEdge(AABB box, Vec3 eye, float yaw, boolean alternate) {
        Vec3 center = box.getCenter();
        double dx = center.x - eye.x, dz = center.z - eye.z;
        if (Math.abs(dx) <= box.getXsize() * .5 && Math.abs(dz) <= box.getZsize() * .5) return null;
        double bearing = Math.toDegrees(Math.atan2(-dx, dz));
        double left = 0, right = 0;
        for (int i = 0; i < 4; i++) {
            double x = ((i & 1) == 0 ? box.minX : box.maxX) - eye.x;
            double z = ((i & 2) == 0 ? box.minZ : box.maxZ) - eye.z;
            double offset = Mth.wrapDegrees(Math.toDegrees(Math.atan2(-x, z)) - bearing);
            left = Math.min(left, offset);
            right = Math.max(right, offset);
        }
        double distance = Math.hypot(dx, dz);
        if (missSide == 0) missSide = Mth.wrapDegrees(yaw - bearing) < (right + left) * .5 ? -1 : 1;
        double margin = Mth.clamp(Math.toDegrees(Math.atan2(.14, distance)), 2.6, 7);
        int side = alternate ? -missSide : missSide;
        double edge = Math.toRadians(bearing + (side < 0 ? left - margin : right + margin));
        // A low target would aim directly into the floor behind it. Keep the ray shallow.
        double height = Math.max(eye.y - distance * .18,
                Mth.clamp(eye.y, box.minY + .55 * box.getYsize(), box.maxY - .08 * box.getYsize()));
        return new Vec3(eye.x - Math.sin(edge) * distance, height, eye.z + Math.cos(edge) * distance);
    }

    void blockedMiss(AABB box, Vec3 eye, Visibility airLane) {
        if (!canSwingAtAir()) return;
        allowed = false;
        // If both sides are obstructed hold still, retaining the draw. Re-evaluate on
        // subsequent attempts, so either side may reopen without periodic oscillation.
        Vec3 other = outsideEdge(box, eye, startYaw, true);
        if (other != null && airLane.clear(eye, other)) {
            missSide = -missSide;
            settled = 0;
        }
    }

    private Vec3 directionAfter(double y, double p, double scale) {
        return DashRotationController.directionVec((float) (startYaw + y * scale),
                Mth.clamp((float) (startPitch + p * scale), -90, 90));
    }

    private static double stopLimited(double speed, double delta, double braking, double tolerance) {
        double distance = Math.abs(delta);
        if (distance <= braking) return speed;
        double ceiling = .5 * (Math.sqrt(braking * braking + 8 * braking * distance) - braking) + tolerance;
        return Mth.clamp(speed, -ceiling, ceiling);
    }

    private void changeIntent(boolean attack) {
        double amplitude = attack ? .065 : .16;
        microYawTarget = random.nextDouble(-amplitude, amplitude);
        microPitchTarget = random.nextDouble(-amplitude, amplitude) * .57;
        overshoot = !attack && random.nextInt(9) == 0 ? random.nextDouble(.12, .38) : 0;
        if (--switchesUntilFocus <= 0) {
            double range = random.nextInt(12) == 0 ? .54 : .13;
            focusTarget = Mth.clamp(.64 * focusTarget + .36 * (.5 - motion.closing() * 1.45
                    + motion.motion() * .22 + (attack ? -.06 : .09)) + random.nextDouble(-range, range), .1, 1.5);
            switchesUntilFocus = random.nextInt(3, 7);
        }
    }

    private void updateFocus() {
        desiredFocusDistance += Mth.clamp((focusTarget - desiredFocusDistance) * .22, -.055, .055);
    }

    private double reaction(long now, boolean attack) {
        if (reactionDelay <= 0) return 0;
        double left = Mth.clamp(1 - (now - reactionStarted) / reactionDelay, 0, 1);
        return left * (attack ? .59 : 1);
    }

    private void choosePhase(long now, boolean attack, boolean inside, boolean risk) {
        if (risk && (!inside || attack || aimError > 7)) {
            phase = Phase.CORRECTING;
            if (!inside || aimError > 12) lastLargeCorrection = now;
        } else if ((phase == Phase.CORRECTING || phase == Phase.RECOVERING)
                && lastLargeCorrection != Long.MIN_VALUE && now - lastLargeCorrection < 350
                && (now - lastLargeCorrection < 130 || angularSpeed > 34)
                && aimError < previousError + 4) {
            phase = Phase.RECOVERING;
        } else if (settled == 0 || aimError > 7 + motion.angularRate()) {
            phase = Phase.STABILIZING;
        } else {
            phase = attack ? Phase.ATTACKING : Phase.TRACKING;
        }
    }

    private void adaptSpeed(boolean inside, boolean nearEdge, boolean slipping) {
        double lag = aimError + .46 * motion.angularRate();
        if (!inside || slipping) targetAngularSpeed = 37 + Math.min(1, lag / 16);
        else if (nearEdge || lag > 10) targetAngularSpeed = 35 + Math.min(2, lag / 10);
        else if (lag > 4) targetAngularSpeed = 33 + (lag - 4) / 3;
        else targetAngularSpeed = 30 + lag * .75;
        angularSpeed += Mth.clamp(targetAngularSpeed - angularSpeed, -1.42, 2.8);
    }

    private void updateMicro() {
        microYawSpeed = .48 * microYawSpeed + .24 * (microYawTarget - microYaw);
        microPitchSpeed = .53 * microPitchSpeed + .16 * (microPitchTarget - microPitch);
        microYaw = Mth.clamp(microYaw + microYawSpeed, -.17, .17);
        microPitch = Mth.clamp(microPitch + microPitchSpeed, -.105, .105);
    }

    private static double approachAcceleration(double speed, double goal, double limit, double gain) {
        return Mth.clamp((goal - speed) * gain, -limit, limit);
    }

    private static double brake(double speed, double delta, double overshoot, double micro) {
        if (speed * delta < 0) return Mth.clamp(speed, -micro, micro);
        double ceiling = Math.abs(delta) + overshoot + micro;
        return Mth.clamp(speed, -ceiling, ceiling);
    }

    private static double correct(double speed, double delta, double gain, double previous, double limit) {
        double floor = Math.copySign(Math.min(Math.abs(delta * gain), limit + Math.max(0, previous * Math.signum(delta))), delta);
        return speed * delta < 0 || Math.abs(speed) < Math.abs(floor) ? floor : speed;
    }

    // During LocalPlayer.tick the other entity may still be one interpolation step behind.
    // Blend toward the known movement within the box, without adding two full predictions.
    static Vec3 trackingPoint(AABB box, Vec3 point, Vec3 lead, Vec3 interpolation) {
        double length = interpolation.length();
        if (Double.isFinite(length) && length > .001 && length <= 1.5) {
            double amount = Math.min(.60, .25 / length);
            Vec3 offset = lead.lerp(interpolation, amount);
            if (offset.lengthSqr() > .25 * .25) offset = offset.normalize().scale(.25);
            return inset(box, point.add(offset));
        }
        return inset(box, point.add(lead));
    }

    // Project a moving target's intended point back onto the current box. Never
    // substitute a larger box, an extended attack range, or a future ray for a real hit.
    static Vec3 sharedPoint(AABB box, Vec3 eye, Vec3 current, Vec3 point, Vec3 shift) {
        Vec3 center = box.getCenter();
        double weight = Mth.clamp((shift.length() - .08) / .24, 0, 1);
        Vec3 offset = point.subtract(center);
        // From the apex of a jump the near body can obscure the feet of a receding target.
        // Prefer a reachable part of the torso until both silhouettes overlap again.
        double height = offset.y * .60 + box.getYsize() * .09;
        if (eye.y > box.maxY && shift.lengthSqr() > .36) height = Math.max(height, box.getYsize() * .21);
        Vec3 future = center.add(shift).add(offset.x * .42, height, offset.z * .42);
        Vec3 ray = future.subtract(eye);
        double len = ray.lengthSqr();
        if (len < 1e-8) return current;
        // Choose a depth near the far face when the two boxes separate along the view.
        double depth = (center.subtract(eye).dot(ray)
                + Mth.clamp(shift.dot(ray) / Math.sqrt(len), -.23, .23) * ray.horizontalDistance()) / len;
        return current.lerp(inset(box, eye.add(ray.scale(Mth.clamp(depth, .05, 1.25)))), weight);
    }

    private static Vec3 inset(AABB b, Vec3 v) {
        double x = b.getXsize() * .06, y = b.getYsize() * .06, z = b.getZsize() * .06;
        return new Vec3(Mth.clamp(v.x, b.minX + x, b.maxX - x), Mth.clamp(v.y, b.minY + y, b.maxY - y),
                Mth.clamp(v.z, b.minZ + z, b.maxZ - z));
    }

    private static boolean intersects(AABB box, Vec3 eye, Vec3 direction, double reach) {
        return box.contains(eye) || box.clip(eye, eye.add(direction.scale(reach))).isPresent();
    }

    /** Feedback must be the actual post-GCD player angles and view vector, never the desired point. */
    void applied(AABB box, Vec3 eye, float yaw, float pitch, Vec3 direction, boolean ready, double reach,
                 Visibility visible) {
        allowed = false;
        if (!prepared || !valid(box, eye, yaw, pitch, reach) || !finite(direction)) {
            settled = 0;
            return;
        }
        prepared = false;
        rotateVector = new Angles(yaw, pitch);
        yawVelocity = Mth.wrapDegrees(yaw - startYaw);
        pitchVelocity = pitch - startPitch;
        aimError = Math.hypot(Mth.wrapDegrees(targetYaw - yaw), targetPitch - pitch);
        Vec3 hit = box.contains(eye) ? eye : box.clip(eye, eye.add(direction.scale(reach))).orElse(null);
        double safeError = Mth.clamp(Math.toDegrees(Math.atan2(box.getSize() * .52,
                Math.max(.1, box.getCenter().distanceTo(eye)))), 3.5, 15);
        boolean aligned = aimingAtAir ? hit == null && aimError <= 1.8
                : hit != null && visible.clear(eye, hit) && aimError <= safeError;
        boolean stable = aligned && Math.hypot(yawVelocity, pitchVelocity) < 8 + Math.min(10, motion.angularRate());
        settled = stable ? Math.min(2, settled + 1) : 0;
        allowed = ready && settled >= 2
                && (motionCheck == null || intersects(motionCheck, eye, direction, reach - motionMargin));
    }

    boolean canStrike() { return allowed && !aimingAtAir; }
    boolean canSwingAtAir() { return allowed && aimingAtAir; }
    double focusDistance() { return desiredFocusDistance; }
    Phase phase() { return phase; }
    Angles rotateVector() { return rotateVector; }
    double aimError() { return aimError; }
    double reactionDelay() { return reactionDelay; }
    Vec3 desiredPoint() { return desiredPoint; }
    RwPoints points() { return points; }
}
