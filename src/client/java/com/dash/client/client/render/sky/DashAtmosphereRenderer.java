package com.dash.client.client.render.sky;

import com.dash.client.client.render.DashGraphicsSettings.Values;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlStateManager;
import org.lwjgl.opengl.GL33C;

import static com.dash.client.client.render.sky.DashSkyRenderer.set;

/** Draws the atmosphere and composites the cloud volume into the native sky target. */
final class DashAtmosphereRenderer implements AutoCloseable {
    private DashShader shader;
    private int cloudSampler;
    private double previousSeconds = -1;
    private float haze;

    void render(DashSkyRenderer.Frame frame, Values settings, int cloudTexture) {
        if (shader == null) {
            shader = DashShader.load(DashSkyRenderer.SHADERS + "fullscreen.vert",
                    DashSkyRenderer.SHADERS + "sky.frag");
            cloudSampler = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        }
        double seconds = System.nanoTime() * 1e-9;
        if (previousSeconds == -1) {
            haze = settings.haze();
        } else {
            double interval = Math.clamp(seconds - previousSeconds, 0, .1);
            haze += (settings.haze() - haze) * (1 - (float) Math.exp(-interval * 4.0));
        }
        previousSeconds = seconds;
        frame.bind(shader);
        set(shader, "uCloudTexture", 0);
        set(shader, "uHasClouds", cloudTexture == 0 ? 0 : 1);
        set(shader, "uStars", settings.stars() ? 1 : 0);
        set(shader, "uAtmosphereSteps", switch (settings.scattering()) {
            case LOW -> 4;
            case MEDIUM -> 7;
            case HIGH -> 10;
            case ULTRA -> 14;
        });
        set(shader, "uHaze", haze);
        set(shader, "uExposure", 1.0F);
        if (cloudTexture != 0) {
            GlStateManager._activeTexture(GL33C.GL_TEXTURE0);
            GlStateManager._bindTexture(cloudTexture);
            GL33C.glBindSampler(0, cloudSampler);
        }
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    void resetWorld() {
        previousSeconds = -1;
    }

    @Override
    public void close() {
        if (shader != null) {
            shader.close();
            shader = null;
            GL33C.glDeleteSamplers(cloudSampler);
            cloudSampler = 0;
        }
    }
}
