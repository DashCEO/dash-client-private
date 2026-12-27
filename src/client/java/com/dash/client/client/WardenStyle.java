package com.dash.client.client;

import java.util.Properties;

/** Per-context statistics. Only the user-selected slot is copied when a run begins. */
final class WardenStyle {
    enum Scene { OPEN, PASSAGE, STAIRS, CHEST }
    enum Metric {
        YAW(180), PITCH(180), WALK(1), START(90), JUMP(2), BRAKE(2);
        final double max;
        Metric(double max) { this.max = max; }
    }

    private static final int WIDTH = Metric.values().length;
    private static final int SIZE = Scene.values().length * WIDTH;
    private static final int MAX_COUNT = 1_000_000;
    private final int[] counts = new int[SIZE];
    private final double[] means = new double[SIZE];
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
        copy.samples = samples;
        return copy;
    }

    void write(Properties values) {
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
