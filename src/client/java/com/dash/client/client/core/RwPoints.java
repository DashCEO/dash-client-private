package com.dash.client.client.core;

import java.util.Arrays;
import java.util.SplittableRandom;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Target-local intent and attention. Coordinates are fractions of the current collision box. */
final class RwPoints {
    enum Zone { HEAD, SHOULDER, UPPER, ARM, BODY, LOWER, LEG }

    private record Anchor(Zone zone, double side, double height, double weight) {}
    private static final Anchor[] ANCHORS = {
        new Anchor(Zone.HEAD,      0,    .895, 1.08),
        new Anchor(Zone.HEAD,    -.20,  .865,  .92), new Anchor(Zone.HEAD,      .20, .865, .92),
        new Anchor(Zone.SHOULDER,-.30,  .755, 1.05), new Anchor(Zone.SHOULDER,  .30, .755, 1.05),
        new Anchor(Zone.UPPER,    0,    .735, 1.32),
        new Anchor(Zone.UPPER,   -.14,  .675, 1.16), new Anchor(Zone.UPPER,     .14, .675, 1.16),
        new Anchor(Zone.ARM,     -.385, .60,   .72), new Anchor(Zone.ARM,       .385,.60, .72),
        new Anchor(Zone.BODY,     0,    .56,  1.24),
        new Anchor(Zone.BODY,    -.16,  .515, 1.00), new Anchor(Zone.BODY,      .16, .515, 1.00),
        new Anchor(Zone.LOWER,    0,    .405,  .80),
        new Anchor(Zone.LEG,     -.17,  .26,   .54), new Anchor(Zone.LEG,       .17, .26, .54),
        new Anchor(Zone.LEG,     -.125, .115,  .32), new Anchor(Zone.LEG,       .125,.115, .32)
    };
    private static final int HISTORY = 12;
    private static final int REGENERATE_AT = 13;
    private static final double LARGE = .34;

    // The id refers to the same anatomical anchor even when its coordinates are refreshed.
    record Point(int id, Zone zone, double side, double height, double depth, double weight) {
        double distance(Point other) {
            if (other == null) return 0;
            return Math.hypot(height - other.height, .36 * Math.hypot(side - other.side, depth - other.depth));
        }
    }

    private final SplittableRandom random;
    private final Point[] set = new Point[ANCHORS.length];
    private final long[] lastUsed = new long[ANCHORS.length];
    private final double[] distances = new double[ANCHORS.length];
    private final Point[] history = new Point[HISTORY];
    private final double[] scores = new double[ANCHORS.length];
    private final double[] draw = new double[ANCHORS.length];
    private final Vec3[] candidates = new Vec3[ANCHORS.length];
    private final double[] recentHoldHistory = new double[8];
    private int count, usedMask, settleSwitches;
    private double sideX = 1, sideZ, attentionStability = .55;
    private double currentHoldTime = 88, holdTimeTarget = 88;
    private long lastSwitchTime;
    private Point current, previous;
    private int generation;

    RwPoints(SplittableRandom random) {
        this.random = random;
        Arrays.fill(lastUsed, Long.MIN_VALUE);
        regenerate();
        drawPreferences();
    }

    private void regenerate() {
        for (int i = 0; i < set.length; ++i) {
            Anchor a = ANCHORS[i];
            set[i] = new Point(i, a.zone, a.side + random.nextDouble(-.025, .025),
                    a.height + random.nextDouble(-.018, .018), random.nextDouble(-.065, .065), a.weight);
        }
        generation++;
        usedMask = 0;
    }

    private Vec3 world(Point p, AABB box) {
        double x = .5 + sideX * p.side - sideZ * p.depth;
        double z = .5 + sideZ * p.side + sideX * p.depth;
        return new Vec3(box.minX + x * box.getXsize(), box.minY + p.height * box.getYsize(),
                box.minZ + z * box.getZsize());
    }

    private Point recent(int index) {
        return history[(count - 1 - index) % HISTORY];
    }

    private boolean repeated(Point point) {
        if (current == null) return false;
        if (point.id == current.id || distances[point.id] < .052) return true;
        if (count >= 3 && point.id == recent(1).id && current.id == recent(2).id) return true;
        if (count >= 3 && point.zone == recent(1).zone && current.zone == recent(2).zone) return true;
        // Reject any repeated three-anchor phrase in the rolling window, including ABCABC.
        for (int i = 1; i + 2 < Math.min(count, HISTORY); ++i) {
            if (point.id == recent(i).id && current.id == recent(i + 1).id
                    && previous.id == recent(i + 2).id) return true;
        }
        return false;
    }

    private double score(Point point, Vec3 world, Vec3 eye, float yaw, float pitch, double lateral,
                         boolean attack, long now) {
        double transition = distances[point.id] = point.distance(current);
        if (repeated(point)) return 0;
        int zoneUses = 0;
        for (int i = 0; i < Math.min(count, HISTORY); i++) {
            if (recent(i).zone == point.zone) zoneUses++;
        }
        if (zoneUses >= 4 || (previous != null && current.zone == point.zone && previous.zone == point.zone))
            return 0;

        Vec3 offset = world.subtract(eye);
        double range = offset.length();
        double yawCost = Math.abs(Mth.wrapDegrees(Math.toDegrees(Math.atan2(-offset.x, offset.z)) - yaw));
        double pitchCost = Math.abs(-Math.toDegrees(Math.atan2(offset.y, offset.horizontalDistance())) - pitch);
        double angle = Math.hypot(yawCost, 1.28 * pitchCost);
        double edge = Math.abs(point.side) + .65 * Math.abs(point.height - .60);
        double safety = 1 / (1 + edge * ((attack ? 2.4 : .24) + .15 * range));
        double recency = lastUsed[point.id] == Long.MIN_VALUE ? 1
                : Mth.clamp((now - lastUsed[point.id]) / 780.0, .10, 1.0);
        double lead = 1 + Mth.clamp(lateral * point.side * 3.5, -.32, .32);
        double cost = 1 + 4.2 * transition + 24 * transition * transition + angle * .058;
        if (transition > LARGE) cost *= 2.25;
        return point.weight * safety * recency * lead / (cost * (1 + .65 * zoneUses));
    }

    Vec3 choose(AABB box, Vec3 eye, float yaw, float pitch, Vec3 relative, double motion,
                boolean attack, boolean recovering, long now, RwRotation.Visibility visible) {
        Vec3 center = box.getCenter();
        double dx = center.x - eye.x, dz = center.z - eye.z;
        double length = Math.hypot(dx, dz);
        if (length > .05) {
            sideX = dz / length;
            sideZ = -dx / length;
        }
        double lateral = relative.x * sideX + relative.z * sideZ;
        attentionStability += (.18 + .20 * motion) * (1 - motion - attentionStability);
        // Fast motion should still allow a hold across more than one 50 ms client tick.
        double attention = Mth.clamp(58 + 46 * attentionStability + (recovering ? 12 : 0), 10, 150);
        holdTimeTarget += (attention - holdTimeTarget) * .24;
        currentHoldTime += (holdTimeTarget - currentHoldTime) * .29;
        Vec3 held = current == null ? null : world(current, box);
        if (held != null && !visible.clear(eye, held)) held = null;
        boolean safe = current != null && Math.abs(current.side) < .325 && current.height > .2;
        if (held != null && (now - lastSwitchTime < currentHoldTime
                || (attack && safe && now - lastSwitchTime < Math.min(150, currentHoldTime + 16)))) return held;

        if (Integer.bitCount(usedMask) >= REGENERATE_AT) regenerate();
        // One weighted draw per change of intent. Only raycast likely choices, in ranked order.
        for (int i = 0; i < set.length; i++) {
            Point p = set[i];
            Vec3 candidate = candidates[i] = world(p, box);
            double weight = score(p, candidate, eye, yaw, pitch, lateral, attack, now);
            scores[i] = weight == 0 ? Double.POSITIVE_INFINITY : draw[i] / weight;
        }
        for (int attempt = 0; attempt < set.length; ++attempt) {
            int best = -1;
            for (int i = 0; i < set.length; ++i) {
                if (!Double.isFinite(scores[i])) continue;
                // Prefer nearby points after a large move. A hard radius can strand us at the
                // bottom of a leg when history or cover excludes every neighbouring anchor.
                if (best < 0 || tier(i) < tier(best) || (tier(i) == tier(best) && scores[i] < scores[best])) best = i;
            }
            if (best < 0) break;
            if (visible.clear(eye, candidates[best])) {
                select(set[best], now, attention, attack);
                return candidates[best];
            }
            scores[best] = Double.POSITIVE_INFINITY;
        }
        // A narrow view through cover may leave only the already held anchor visible.
        return held;
    }

    private int tier(int index) {
        return settleSwitches == 0 || distances[index] <= .225 ? 0 : distances[index] <= LARGE ? 1 : 2;
    }

    private void drawPreferences() {
        for (int i = 0; i < draw.length; i++) draw[i] = -Math.log1p(-random.nextDouble());
    }

    private void select(Point point, long now, double attention, boolean attack) {
        previous = current;
        current = point;
        boolean large = distances[point.id] > LARGE;
        settleSwitches = large ? 3 : Math.max(0, settleSwitches - 1);
        if (count > 0) recentHoldHistory[(count - 1) % recentHoldHistory.length] =
                Mth.clamp(now - lastSwitchTime, 10, 150);
        double past = 0;
        int n = Math.min(count, recentHoldHistory.length);
        for (int i = 0; i < n; i++) past += recentHoldHistory[i];
        // Account for the hold that actually elapsed on the discrete tick clock.
        double historyBias = n == 0 ? 0 : Mth.clamp((attention - past / n) * .26, -10, 10);
        double variation = 20 + 9 * attentionStability;
        holdTimeTarget = Mth.clamp(.40 * holdTimeTarget + .60 * attention + historyBias
                + (large ? 16 : 0) + (attack ? 7 : 0) + random.nextDouble(-variation, variation), 10, 150);
        currentHoldTime += .62 * (holdTimeTarget - currentHoldTime);
        lastSwitchTime = lastUsed[point.id] = now;
        usedMask |= 1 << point.id;
        history[count++ % HISTORY] = point;
        // Keep the same weighted race across failed visibility probes.
        drawPreferences();
    }

    Point current() { return current; }
    int generation() { return generation; }
    double holdTime() { return currentHoldTime; }
    long switchTime() { return lastSwitchTime; }
}
