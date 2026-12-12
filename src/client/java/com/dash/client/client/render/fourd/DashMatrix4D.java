package com.dash.client.client.render.fourd;

import java.util.Arrays;

/** A row-major linear transformation on four-dimensional column vectors. */
public final class DashMatrix4D {
    private final float[] values = new float[16];

    public DashMatrix4D() {
        identity();
    }

    public DashMatrix4D identity() {
        Arrays.fill(values, 0.0F);
        for (int index = 0; index < 4; index++) {
            values[index * 4 + index] = 1.0F;
        }
        return this;
    }

    /** Left-multiplies a plane rotation. Calls apply to a vector in the order made. */
    public DashMatrix4D rotate(Dash4DRenderer.Plane plane, float radians) {
        if (!Float.isFinite(radians)) {
            throw new IllegalArgumentException("A 4D rotation angle must be finite.");
        }
        float cos = (float) Math.cos(radians);
        float sin = (float) Math.sin(radians);
        int first = plane.firstAxis() * 4;
        int second = plane.secondAxis() * 4;
        for (int column = 0; column < 4; column++) {
            float a = values[first + column];
            float b = values[second + column];
            values[first + column] = cos * a - sin * b;
            values[second + column] = sin * a + cos * b;
        }
        return this;
    }

    public void transform(Dash4DRenderer.Vertex4D point, float[] result) {
        for (int index = 0; index < 4; index++) {
            int row = index * 4;
            result[index] = values[row] * point.x() + values[row + 1] * point.y()
                    + values[row + 2] * point.z() + values[row + 3] * point.w();
        }
    }
}
