package com.dash.client.client.core;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** A short spatial history in blocks per client tick. The observer can be moving too. */
final class RwMotion {
    private static final int WINDOW = 6;
    private final Vec3[] positions = new Vec3[WINDOW];
    private final Vec3[] observers = new Vec3[WINDOW];
    private int head, count;
    private Vec3 previousVelocity = Vec3.ZERO;
    private Vec3 velocity = Vec3.ZERO;
    private boolean changedDirection;
    private double consistency, motion, closing, angularRate;

    boolean discontinuity(Vec3 center, Vec3 eye) {
        if (count == 0) return false;
        int last = (head + WINDOW - 1) % WINDOW;
        return center.distanceToSqr(positions[last]) > 9 || eye.distanceToSqr(observers[last]) > 9;
    }

    void sample(Vec3 center, Vec3 eye) {
        int last = (head + WINDOW - 1) % WINDOW;
        positions[head] = center;
        observers[head] = eye;
        head = (head + 1) % WINDOW;
        count = Math.min(WINDOW, count + 1);
        if (count == 1) return;
        Vec3 relative = center.subtract(eye);
        Vec3 newest = relative.subtract(positions[last].subtract(observers[last]));
        double speed = newest.length();
        double oldSpeed = velocity.length();
        double cos = oldSpeed * speed > .0001 ? newest.dot(velocity) / (oldSpeed * speed) : 1;
        changedDirection = oldSpeed > .045 && (speed < .012 || cos < .40);
        previousVelocity = velocity;
        // A turn invalidates the lead from the previous leg; keep it only for the reaction lag.
        Vec3 sum = newest;
        double weights = 1, weight = 1;
        if (!changedDirection && speed > .002) {
            for (int i = 2; i < count; ++i) {
                int older = (last + WINDOW - 1) % WINDOW;
                Vec3 delta = positions[last].subtract(positions[older])
                        .subtract(observers[last].subtract(observers[older]));
                if (newest.dot(delta) <= 0) break;
                weight *= .66;
                sum = sum.add(delta.scale(weight));
                weights += weight;
                last = older;
            }
        }
        velocity = sum.scale(1 / weights);
        consistency = changedDirection ? 0
                : Mth.lerp(.34, consistency, Mth.clamp(cos * (weights - 1), 0, 1));
        double distance = Math.max(.10, relative.length());
        closing = -velocity.dot(relative) / distance;
        double lateral = Math.sqrt(Math.max(0, velocity.lengthSqr() - closing * closing));
        angularRate = Math.toDegrees(Math.atan2(lateral, distance));
        motion = Mth.clamp(angularRate / 9 + Math.abs(closing) * .95, 0, 1);
    }

    Vec3 predict(double lag) {
        Vec3 lead = velocity.scale(.46 * consistency * (1 - lag))
                .add(previousVelocity.subtract(velocity).scale(.22 * lag));
        double length = lead.length();
        return length > .14 ? lead.scale(.14 / length) : lead;
    }

    /**
     * Short horizon for a second, conservative ray test. The remote entity can still
     * be interpolating when we move. Use only consistent world-space steps here.
     * Using relative velocity twice would add the player's own sprint or jump.
     */
    Vec3 checkOffset(Vec3 interpolation) {
        double length = interpolation.length();
        if (!Double.isFinite(length) || length > 1.5) return Vec3.ZERO;
        if (count < 3) return interpolation;
        int i = (head + WINDOW - 1) % WINDOW;
        Vec3 a = positions[i], b = positions[(i + WINDOW - 1) % WINDOW];
        Vec3 step = a.subtract(b).multiply(1, 0, 1);
        Vec3 prior = b.subtract(positions[(i + WINDOW - 2) % WINDOW]).multiply(1, 0, 1);
        double speed = step.length();
        double stable = Math.min(speed, prior.length());
        if (stable < .025 || speed > .6 || step.dot(prior) < speed * prior.length() * .8
                || step.dot(interpolation) < speed * length * .75) return interpolation;
        // Parallel runners can have almost zero relative speed while the rendered
        // opponent trails its new location along the ray. Allow for two updates
        // away from the eye only. Do not extrapolate on a stop or reversal.
        Vec3 relative = a.subtract(observers[i]);
        boolean receding = step.dot(relative) > speed * relative.horizontalDistance() * .70;
        double ahead = receding ? Math.min(.70, 2.05 * stable) : Math.min(.52, 1.75 * stable);
        return interpolation.add(step.scale(Math.min(ahead, 1.5 - length) / speed));
    }

    Vec3 velocity() { return velocity; }
    double motion() { return motion; }
    double closing() { return closing; }
    double angularRate() { return angularRate; }
    boolean changedDirection() { return changedDirection; }
}
