package com.dash.client.client.render.threed;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Camera for isolated Dash scenes. All distances are in scene coordinates. */
public final class DashCamera {
    private static final Vector3fc ORIGIN = new Vector3f();
    private static final Vector3fc DEFAULT_EYE = new Vector3f(0, 0, 6);
    private static final Vector3fc UP = new Vector3f(0, 1, 0);
    private static final float NEAR = 0.05F;
    private static final float FAR = 100F;

    private final Vector3f position = new Vector3f();
    private final Matrix4f viewProjection;

    private DashCamera(Matrix4f projection, Vector3fc eye, Vector3fc target) {
        if (!eye.isFinite() || !target.isFinite() || eye.distanceSquared(target) < NEAR * NEAR) {
            throw new IllegalArgumentException("Camera eye and target must be finite and separate");
        }
        position.set(eye);
        Vector3f direction = target.sub(eye, new Vector3f()).normalize();
        Vector3fc up = Math.abs(direction.dot(UP)) < 0.999F ? UP : new Vector3f(0, 0, 1);
        viewProjection = projection.lookAt(eye, target, up);
    }

    public static DashCamera perspective(float aspect) {
        return perspective(aspect, 45, DEFAULT_EYE, ORIGIN);
    }

    public static DashCamera perspective(float aspect, Vector3fc eye, Vector3fc target) {
        return perspective(aspect, 45, eye, target);
    }

    public static DashCamera perspective(float aspect, float fovDegrees, Vector3fc eye, Vector3fc target) {
        positive(aspect, "Camera aspect");
        if (!(fovDegrees > 1 && fovDegrees < 179)) {
            throw new IllegalArgumentException("Perspective field of view must be between 1 and 179 degrees");
        }
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(fovDegrees), aspect, NEAR, FAR);
        return new DashCamera(projection, eye, target);
    }

    public static DashCamera orthographic(float aspect) {
        return orthographic(aspect, 2.4F, DEFAULT_EYE, ORIGIN);
    }

    public static DashCamera orthographic(float aspect, float verticalHalfExtent, Vector3fc eye, Vector3fc target) {
        positive(aspect, "Camera aspect");
        positive(verticalHalfExtent, "Orthographic half extent");
        float halfWidth = verticalHalfExtent * aspect;
        positive(halfWidth, "Orthographic half width");
        Matrix4f projection = new Matrix4f().ortho(-halfWidth, halfWidth, -verticalHalfExtent, verticalHalfExtent,
                NEAR, FAR);
        return new DashCamera(projection, eye, target);
    }

    public Matrix4fc viewProjection() {
        return viewProjection;
    }

    public Vector3fc position() {
        return position;
    }

    private static void positive(float value, String label) {
        if (!(value > 0) || !Float.isFinite(value)) {
            throw new IllegalArgumentException(label + " must be finite and positive");
        }
    }
}
