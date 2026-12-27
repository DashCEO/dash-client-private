package com.dash.client.client.render.sky;

import com.dash.client.client.Atmosphere;
import com.dash.client.client.Atmosphere.Parameter;
import com.dash.client.client.AtmosphereEffects;
import com.dash.client.client.render.DashGraphicsSettings.Values;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlStateManager;
import org.lwjgl.opengl.GL33C;

import static com.dash.client.client.render.sky.DashSkyRenderer.set;

/** Draws the atmosphere and composites the cloud volume into the native sky target. */
final class DashAtmosphereRenderer implements AutoCloseable {
    private DashShader shader;
    private DashShader cloudComposite;
    private int cloudSampler;
    private double previousSeconds = -1;
    private float haze;

    void render(DashSkyRenderer.Frame frame, Values settings, int cloudTexture) {
        if (shader == null) {
            shader = DashShader.load(DashSkyRenderer.SHADERS + "fullscreen.vert",
                    DashSkyRenderer.SHADERS + "sky.frag");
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
        boolean pack = DashSkyRenderer.shaderPackActive();
        set(shader, "uPackLayer", pack ? 1 : 0);
        if (pack) {
            GL33C.glUniform3f(shader.uniform("uPackClouds"),
                    Parameter.CLOUD.sunrise(), Parameter.CLOUD.midnight(), Parameter.CLOUD_WARMTH.sunrise());
            GL33C.glUniform3f(shader.uniform("uAtmosphere"), Atmosphere.packStrength(0),
                    Atmosphere.packStrength(1), Atmosphere.packStrength(2));
        }
        AtmosphereEffects.bindSkyBolt(shader);
        GL33C.glUniform3f(shader.uniform("uSunDirection"), frame.baseSunX, frame.baseSunY, 0);
        GL33C.glUniform2f(shader.uniform("uDawnDirection"), DashSkyRenderer.Frame.DAWN_X, DashSkyRenderer.Frame.DAWN_Y);
        GL33C.glUniform4f(shader.uniform("uSkyPresets"),
                (pack ? Atmosphere.sunriseWeight() : frame.sunrise) * Parameter.SKY.sunrise(),
                (pack ? Atmosphere.midnightWeight() : frame.midnight) * Parameter.SKY.midnight(),
                Parameter.COLOR.sunrise(), Parameter.COLOR.midnight());
        GL33C.glUniform3f(shader.uniform("uHazeStars"),
                Parameter.FOG.sunrise(), Parameter.FOG.midnight(), Parameter.STARS.midnight());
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
        float opacity = Atmosphere.customSkyOpacity();
        set(shader, "uOpacity", opacity);
        if (pack) {
            // Screen the light into the existing sky. Preserve destination alpha,
            // sun highlights and the pack's cloud detail without sampling a live attachment.
            GlStateManager._enableBlend();
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            GlStateManager._blendFuncSeparate(GL33C.GL_ONE_MINUS_DST_COLOR, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                    GL33C.GL_ZERO, GL33C.GL_ONE);
        } else if (opacity < .999F) {
            GlStateManager._enableBlend();
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            GlStateManager._blendFuncSeparate(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                    GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA);
        }
        if (cloudTexture != 0) {
            bindCloudTexture(cloudTexture);
        }
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    void renderCloudsOverVanilla(int cloudTexture) {
        if (cloudComposite == null) {
            cloudComposite = DashShader.load(DashSkyRenderer.SHADERS + "fullscreen.vert",
                    DashSkyRenderer.SHADERS + "cloud_composite.frag");
        }
        cloudComposite.bind();
        set(cloudComposite, "uCloudTexture", 0);
        set(cloudComposite, "uOpacity", Atmosphere.customSkyOpacity());
        bindCloudTexture(cloudTexture);
        GlStateManager._enableBlend();
        GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
        GlStateManager._blendFuncSeparate(GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    private void bindCloudTexture(int texture) {
        if (cloudSampler == 0) {
            cloudSampler = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(cloudSampler, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        }
        GlStateManager._activeTexture(GL33C.GL_TEXTURE0);
        GlStateManager._bindTexture(texture);
        GL33C.glBindSampler(0, cloudSampler);
    }

    void resetWorld() {
        previousSeconds = -1;
    }

    @Override
    public void close() {
        if (shader != null) {
            shader.close();
            shader = null;
        }
        if (cloudComposite != null) {
            cloudComposite.close();
            cloudComposite = null;
        }
        if (cloudSampler != 0) {
            GL33C.glDeleteSamplers(cloudSampler);
            cloudSampler = 0;
        }
    }
}
