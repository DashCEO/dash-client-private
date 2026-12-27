package com.dash.client.client;

import java.util.Properties;

/** Per-context statistics. Only the user-selected slot is copied when a run begins. */
final class WardenStyle {
    enum Scene { OPEN, PASSAGE, STAIRS, CHEST }
    enum Metric {
        YAW(180), PITCH(180), WALK(1), START(90), JUMP(2), BRAKE(2),
        VIEW(180), SPRINT(1), STRAFE(1), MOVING_TURN(1), JUMP_PERIOD(60),
        REACH(8), HIT_HEIGHT(1), DWELL(40), LEAD(40);
        final double max;
        Metric(double max) { this.max = max; }
    }

    private static final int WIDTH = Metric.values().length;
    private static final int SIZE = Scene.values().length * WIDTH;
    private static final int MAX_COUNT = 1_000_000;
    private final int[] counts = new int[SIZE];
    private final double[] means = new double[SIZE];
    private final WardenTurns[] turns = new WardenTurns[Scene.values().length];
    private long samples;

    private static int index(Scene scene, Metric metric) {
        return scene.ordinal() * WIDTH + metric.ordinal();
    }

    void add(Scene scene, Metric metric, double value) {
        if (!Double.isFinite(value) || value < 0 || value > metric.max) return;
        int i = index(scene, metric);
        if (counts[i] < MAX_COUNT) counts[i]++;
        means[i] += (value - means[i]) / counts[i];
        samples++;
    }

    long samples() { return samples; }
    boolean empty() { return samples == 0; }
    int count(Scene scene, Metric metric) { return counts[index(scene, metric)]; }
    double mean(Scene scene, Metric metric, double fallback) {
        int i = index(scene, metric);
        return counts[i] == 0 ? fallback : means[i];
    }

    WardenTurns turns(Scene scene) { return turns[scene.ordinal()]; }

    void recordTurn(Scene scene, double[] yaw, double[] tilt, int ticks) {
        if (ticks < 2 || yaw[ticks] < 8 || yaw[ticks] > 200) return;
        if (turns(scene) == null) turns[scene.ordinal()] = new WardenTurns();
        turns(scene).add(yaw, tilt, ticks);
    }

    double stride(Scene scene, Metric metric, double fallback) {
        return mean(scene, metric, mean(Scene.OPEN, metric, fallback));
    }

    float cruisingPitch(Scene scene, float fallback) {
        double pitch = stride(scene, Metric.VIEW, Double.NaN) - 90;
        return Double.isFinite(pitch) ? (float) Math.clamp(pitch, -40, 55) : fallback;
    }

    boolean sprints(Scene scene) {
        // Older lessons have speed but no sprint fraction. Only infer a brisk pace
        // on level ground, never a sprint on a ledge or in a congested passage.
        return scene == Scene.OPEN && mean(scene, Metric.SPRINT,
                mean(scene, Metric.WALK, 0) >= .25 ? 1 : 0) >= .5;
    }

    int dwellTicks() {
        return Math.clamp(Math.round(mean(Scene.CHEST, Metric.DWELL, 1)), 1, 30);
    }

    double preferredReach() { return mean(Scene.CHEST, Metric.REACH, -1); }
    double aimHeight() { return Math.clamp(mean(Scene.CHEST, Metric.HIT_HEIGHT, .5), .12, .83); }
    double approachLead() {
        double ticks = mean(Scene.CHEST, Metric.LEAD, 8);
        return Math.clamp(ticks * stride(Scene.CHEST, Metric.WALK, .215), .65, 3.3);
    }

    boolean detailed() {
        for (Scene scene : Scene.values()) {
            if (turns(scene) != null) return true;
            for (Metric metric : Metric.values())
                if (metric.ordinal() >= Metric.VIEW.ordinal() && count(scene, metric) > 0) return true;
        }
        return false;
    }

    // Map demonstrated motion to the existing controller's bounded turn easing.
    int camera(Scene scene, Metric axis, int fallback) {
        double rate = mean(scene, axis, -1);
        if (rate < 0) return fallback;
        return Math.clamp(Math.round(108 - 4 * rate), 0, 100);
    }

    int movement(Scene scene, int fallback) {
        double walk = mean(scene, Metric.WALK, -1);
        double start = mean(scene, Metric.START, -1);
        if (walk < 0 && start < 0) return fallback;
        // Lower walking pace and smaller turn left at takeoff favor earlier easing.
        double pace = walk < 0 ? fallback : Math.clamp((.31 - walk) * 500, 0, 100);
        return (int) Math.round(start < 0 ? pace : .6 * pace + .4 * Math.clamp(100 - 3 * start, 0, 100));
    }

    double jumpDistanceSquared() {
        double distance = mean(Scene.STAIRS, Metric.JUMP, -1);
        if (distance < 0) return 2.7;
        // Keep the vanilla jump inside the navigator's safe approach window.
        return Math.clamp(distance * distance, .85 * .85, 2.7);
    }

    double stopRadiusSquared(Scene scene) {
        double coast = mean(scene, Metric.BRAKE, -1);
        if (coast < 0) return .15;
        double radius = Math.clamp(coast + .11, .21, Math.sqrt(.15));
        return radius * radius;
    }

    WardenStyle copy() {
        WardenStyle copy = new WardenStyle();
        System.arraycopy(counts, 0, copy.counts, 0, SIZE);
        System.arraycopy(means, 0, copy.means, 0, SIZE);
        for (int i = 0; i < turns.length; i++) if (turns[i] != null) copy.turns[i] = turns[i].copy();
        copy.samples = samples;
        return copy;
    }

    void write(Properties values) {
        for (Scene scene : Scene.values()) if (turns(scene) != null)
            turns(scene).write(values, scene + ".CURVE_");
        for (Scene scene : Scene.values()) for (Metric metric : Metric.values()) {
            int i = index(scene, metric);
            if (counts[i] != 0) values.setProperty(scene + "." + metric, counts[i] + "," + means[i]);
        }
    }

    static WardenStyle read(Properties values) {
        WardenStyle result = new WardenStyle();
        for (String key : values.stringPropertyNames()) {
            int split = key.indexOf('.');
            if (split <= 0) throw new IllegalArgumentException("Invalid Teach key");
            Scene scene = Scene.valueOf(key.substring(0, split));
            if (key.startsWith("CURVE_", split + 1)) {
                if (result.turns(scene) == null) result.turns[scene.ordinal()] = new WardenTurns();
                result.turns(scene).read(key.substring(split + 7), values.getProperty(key));
                continue;
            }
            Metric metric = Metric.valueOf(key.substring(split + 1));
            String[] parts = values.getProperty(key).split(",", -1);
            if (parts.length != 2) throw new IllegalArgumentException("Invalid Teach statistic");
            int n = Integer.parseInt(parts[0]);
            double value = Double.parseDouble(parts[1]);
            if (n < 1 || n > MAX_COUNT || !Double.isFinite(value) || value < 0 || value > metric.max)
                throw new IllegalArgumentException("Teach statistic out of range");
            int i = index(scene, metric);
            result.counts[i] = n;
            result.means[i] = value;
            result.samples += n;
        }
        return result;
    }
}
