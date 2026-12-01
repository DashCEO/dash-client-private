package com.dash.client.client.render.sky;

import com.dash.client.client.render.DashGraphicsSettings.Values;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashShader;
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

    int render(DashSkyRenderer.Frame frame, Values settings, int width, int height) {
        if (shader == null) {
            shader = DashShader.load(DashSkyRenderer.SHADERS + "fullscreen.vert",
                    DashSkyRenderer.SHADERS + "clouds.frag");
        }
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

        target.resize(Math.max(1, Math.round(width * settings.resolution())),
                Math.max(1, Math.round(height * settings.resolution())));
        target.bind();
        frame.bind(shader);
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
        return target.colorTextureId();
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
