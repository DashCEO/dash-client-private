package com.dash.client.client.render.sky;

import com.dash.client.client.Atmosphere.Parameter;
import com.dash.client.client.render.DashGraphicsSettings.Values;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlStateManager;
import org.lwjgl.opengl.GL33C;

import static com.dash.client.client.render.sky.DashSkyRenderer.set;

/** Rasterizes a raymarched volume into a reusable premultiplied cloud texture. */
final class DashVolumetricCloudRenderer implements AutoCloseable {
    private final DashFramebuffer target = new DashFramebuffer("Dash volumetric clouds", false);
    private DashShader shader;
    private double previousSeconds = -1;
    private float altitude, thickness, density, coverage, speed, scale;
    private float formationMix = 1;
    private int lastFormation;
    private int formation;
    private float windTime;
    private int clipX, clipY, clipWidth, clipHeight;

    int render(DashSkyRenderer.Frame frame, Values settings, int width, int height) {
        var formationTarget = settings.formation();
        float desiredThickness = switch (formationTarget) {
            case CUMULUS -> 58;
            case LAYERED -> 28;
            case STORM -> 108;
        };
        double seconds = System.nanoTime() * 1e-9;
        if (previousSeconds == -1) {
            altitude = settings.altitude();
            thickness = desiredThickness;
            density = settings.density();
            coverage = settings.coverage();
            speed = settings.speed();
            scale = settings.scale();
            formation = lastFormation = formationTarget.ordinal();
            formationMix = 1;
        } else {
            float interval = (float) Math.clamp(seconds - previousSeconds, 0, .1);
            float step = 1 - (float) Math.exp(-interval * 4.0);
            altitude += (settings.altitude() - altitude) * step;
            thickness += (desiredThickness - thickness) * step;
            density += (settings.density() - density) * step;
            coverage += (settings.coverage() - coverage) * step;
            speed += (settings.speed() - speed) * step;
            scale += (settings.scale() - scale) * step;
            if (formation != formationTarget.ordinal()) {
                lastFormation = formationMix >= .5F ? formation : lastFormation;
                formation = formationTarget.ordinal();
                formationMix = 0;
            }
            formationMix = Math.min(1, formationMix + interval * 1.7F);
            windTime += interval * speed;
        }
        previousSeconds = seconds;

        int bufferWidth = Math.max(1, Math.round(width * settings.resolution()));
        int bufferHeight = Math.max(1, Math.round(height * settings.resolution()));
        clipToVisibleClouds(frame, bufferWidth, bufferHeight);
        if (clipWidth == 0 || clipHeight == 0) {
            return 0;
        }
        if (shader == null) {
            shader = DashShader.load(DashSkyRenderer.SHADERS + "fullscreen.vert",
                    DashSkyRenderer.SHADERS + "clouds.frag");
        }
        target.resize(bufferWidth, bufferHeight);
        boolean clipped = clipWidth != bufferWidth || clipHeight != bufferHeight;
        if (clipped) {
            target.clear(0, 0, 0, 0);
            GlStateManager._scissorBox(clipX, clipY, clipWidth, clipHeight);
            GlStateManager._enableScissorTest();
        } else {
            target.bind();
        }
        frame.bind(shader);
        GL33C.glUniform3f(shader.uniform("uSunDirection"), frame.sunX, frame.sunY, 0);
        GL33C.glUniform4f(shader.uniform("uCloudPresets"), frame.sunrise, frame.midnight,
                Parameter.CLOUD_WARMTH.sunrise() * Parameter.COLOR.sunrise(), frame.cloudVisibility);
        GL33C.glUniform2f(shader.uniform("uCameraXZ"), frame.x, frame.z);
        bindDensityParameters(shader, frame.rain);
        set(shader, "uCloudSteps", switch (settings.cloudQuality()) {
            case LOW -> 22;
            case MEDIUM -> 36;
            case HIGH -> 50;
            case ULTRA -> 72;
        });
        set(shader, "uLightSteps", switch (settings.cloudQuality()) {
            case LOW -> 2;
            case MEDIUM -> 3;
            case HIGH -> 4;
            case ULTRA -> 5;
        });
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
        if (clipped) {
            GlStateManager._disableScissorTest();
        }
        return target.colorTextureId();
    }

    private void clipToVisibleClouds(DashSkyRenderer.Frame frame, int width, int height) {
        clipX = clipY = 0;
        clipWidth = width;
        clipHeight = height;

        // The most expanded formation is at most 1.35 times the base thickness.
        float top = altitude + Math.max(thickness, 4) * 1.35F;
        if (frame.y >= altitude && frame.y <= top) {
            return;
        }

        // The sign of the world-space ray's Y is linear in NDC before normalization.
        // Keep every ray pointing toward the slab based on the actual camera matrices.
        float sign = frame.y < altitude ? 1 : -1;
        float x = sign * rayVerticalCoefficient(frame, 0);
        float y = sign * rayVerticalCoefficient(frame, 4);
        float offset = sign * (rayVerticalCoefficient(frame, 8) + rayVerticalCoefficient(frame, 12)) + .00001F;
        float radius = Math.abs(x) + Math.abs(y);
        if (offset + radius <= 0) {
            clipWidth = clipHeight = 0;
        } else if (offset - radius < 0) {
            boolean horizontal = Math.abs(x) > Math.abs(y);
            float slope = horizontal ? x : y;
            float other = horizontal ? y : x;
            int size = horizontal ? width : height;
            float edge = .5F * size * (1 - (offset + Math.abs(other)) / slope);
            // Keep a texel of padding at the scissor edge for bilinear sampling.
            int start = slope > 0 ? Math.clamp((int) Math.floor(edge) - 1, 0, size) : 0;
            int end = slope < 0 ? Math.clamp((int) Math.ceil(edge) + 1, 0, size) : size;
            if (horizontal) {
                clipX = start;
                clipWidth = end - start;
            } else {
                clipY = start;
                clipHeight = end - start;
            }
        }
    }

    private static float rayVerticalCoefficient(DashSkyRenderer.Frame frame, int column) {
        return frame.inverseView[1] * frame.inverseProjection[column]
                + frame.inverseView[5] * frame.inverseProjection[column + 1]
                + frame.inverseView[9] * frame.inverseProjection[column + 2];
    }

    void bindDensityParameters(DashShader shader, float rain) {
        set(shader, "uCloudAltitude", altitude);
        set(shader, "uCloudThickness", thickness);
        set(shader, "uDensity", density);
        set(shader, "uCoverage", coverage);
        set(shader, "uRain", rain);
        // Advance the displacement itself, so changing wind speed never teleports the volume.
        set(shader, "uTime", windTime);
        set(shader, "uSpeed", 1.0F);
        set(shader, "uScale", scale);
        set(shader, "uPreviousFormation", lastFormation);
        set(shader, "uFormation", formation);
        set(shader, "uFormationMix", formationMix);
    }

    float altitude() {
        return altitude;
    }

    float thickness() {
        return thickness;
    }

    float windTime() {
        return windTime;
    }

    int width() {
        return target.width();
    }

    int height() {
        return target.height();
    }

    void releaseTarget() {
        target.close();
        previousSeconds = -1;
    }

    void resetWorld() {
        releaseTarget();
        windTime = 0;
    }

    @Override
    public void close() {
        if (shader != null) {
            shader.close();
            shader = null;
        }
    }
}
