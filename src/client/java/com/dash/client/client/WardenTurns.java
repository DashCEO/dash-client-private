package com.dash.client.client;

import java.util.Properties;

/** A compact, direction-independent example for each size of turn. No coordinates or key logs. */
final class WardenTurns {
    static final int PHASES = 8;
    private static final int LIMIT = 100_000;
    private final Curve[] curves = new Curve[3];

    static final class Curve {
        private int count;
        private double duration, degrees;
        private final double[] progress = new double[PHASES + 1];
        private final double[] rise = new double[PHASES + 1];

        private Curve() { progress[PHASES] = 1; }

        double ticks(double angle) {
            return duration * Math.sqrt(Math.clamp(angle / degrees, .38, 2.5));
        }

        double at(double fraction) { return interpolate(progress, fraction * PHASES, PHASES); }
        double tilt(double fraction) { return interpolate(rise, fraction * PHASES, PHASES); }

        private static double interpolate(double[] samples, double x, int end) {
            double t = Math.clamp(x, 0, end);
            int lo = (int) t;
            return samples[lo] + (samples[Math.min(lo + 1, end)] - samples[lo]) * (t - lo);
        }

        private void add(double[] yaw, double[] pitch, int ticks) {
            count = Math.min(LIMIT, count + 1);
            degrees += (yaw[ticks] - degrees) / count;
            duration += (ticks - duration) / count;
            for (int i = 1; i < PHASES; i++) {
                double at = (double) i * ticks / PHASES;
                double f = interpolate(yaw, at, ticks) / yaw[ticks];
                // Separate the demonstrated arc from the total change in elevation.
                double dy = interpolate(pitch, at, ticks) - pitch[ticks] * f;
                progress[i] += (f - progress[i]) / count;
                rise[i] += (Math.clamp(dy, -14, 14) - rise[i]) / count;
            }
        }

        private Curve copy() {
            Curve copy = new Curve();
            copy.count = count;
            copy.degrees = degrees;
            copy.duration = duration;
            System.arraycopy(progress, 0, copy.progress, 0, progress.length);
            System.arraycopy(rise, 0, copy.rise, 0, rise.length);
            return copy;
        }

        private String encode() {
            StringBuilder s = new StringBuilder().append(count).append(',').append(duration).append(',').append(degrees);
            for (int i = 1; i < PHASES; i++) s.append(',').append(progress[i]).append(',').append(rise[i]);
            return s.toString();
        }

        private static Curve decode(String raw) {
            String[] fields = raw.split(",", -1);
            if (fields.length != 3 + (PHASES - 1) * 2) throw new IllegalArgumentException("Incomplete Teach turn");
            Curve c = new Curve();
            c.count = Integer.parseInt(fields[0]);
            if (c.count < 1 || c.count > LIMIT) throw new IllegalArgumentException("Teach turn count");
            c.duration = bounded(fields[1], 2, 40);
            c.degrees = bounded(fields[2], 8, 200);
            for (int i = 1; i < PHASES; i++) {
                c.progress[i] = bounded(fields[2 * i + 1], c.progress[i - 1], 1);
                c.rise[i] = bounded(fields[2 * i + 2], -14, 14);
            }
            return c;
        }

        private static double bounded(String text, double min, double max) {
            double v = Double.parseDouble(text);
            if (!Double.isFinite(v) || v < min || v > max) throw new IllegalArgumentException("Invalid turn sample");
            return v;
        }
    }

    private static int band(double angle) { return angle < 35 ? 0 : angle < 95 ? 1 : 2; }

    Curve closest(double angle) {
        int i = band(angle);
        if (curves[i] != null) return curves[i];
        if (i != 1) return curves[1];
        return curves[angle < 60 ? 0 : 2];
    }

    void add(double[] yaw, double[] pitch, int ticks) {
        int i = band(yaw[ticks]);
        if (curves[i] == null) curves[i] = new Curve();
        curves[i].add(yaw, pitch, ticks);
    }

    WardenTurns copy() {
        WardenTurns result = new WardenTurns();
        for (int i = 0; i < curves.length; i++) if (curves[i] != null) result.curves[i] = curves[i].copy();
        return result;
    }

    void write(Properties values, String prefix) {
        for (int i = 0; i < curves.length; i++)
            if (curves[i] != null) values.setProperty(prefix + i, curves[i].encode());
    }

    void read(String key, String value) {
        int i = Integer.parseInt(key);
        if (i < 0 || i >= curves.length || !Integer.toString(i).equals(key)) throw new IllegalArgumentException("Turn size");
        curves[i] = Curve.decode(value);
        if (band(curves[i].degrees) != i) throw new IllegalArgumentException("Mismatched turn size");
    }
}
