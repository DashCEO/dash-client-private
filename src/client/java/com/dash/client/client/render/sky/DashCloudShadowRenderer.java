package com.dash.client.client.render.sky;

import com.dash.client.DashClient;
import com.dash.client.client.Atmosphere;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashGlState;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL33C;

import static com.dash.client.client.render.sky.DashSkyRenderer.SHADERS;
import static com.dash.client.client.render.sky.DashSkyRenderer.set;

/** Projects cached cloud opacity onto solid and cutout terrain after its opaque pass. */
final class DashCloudShadowRenderer implements AutoCloseable {
    private static final int MAP_SIZE = 96;
    private static final int BLOCKS_PER_TEXEL = 8;
    private static final float MAP_SPAN = MAP_SIZE * BLOCKS_PER_TEXEL;
    private static final long MAP_UPDATE_NANOS = 200_000_000L;
    private static final float MIN_SUN_HEIGHT = .18F;

    private final DashFramebuffer map = new DashFramebuffer("Dash cloud shadow map", false);
    private DashShader mapShader;
    private DashShader composite;
    private int depthSampler;
    private int mapSampler;
    private long updated;
    private float centerX, centerZ, mapSlope, mapWind;
    private boolean failed;

    boolean render(DashSkyRenderer.Frame frame, DashVolumetricCloudRenderer clouds, int vao) {
        if (failed || frame.sunY <= MIN_SUN_HEIGHT || frame.rain >= .95F || frame.skyLight <= 3
                || !(RenderSystem.getDevice() instanceof GlDevice device)) {
            return false;
        }
        var target = Minecraft.getInstance().getMainRenderTarget();
        if (!(target.getColorTextureView() instanceof GlTextureView color)
                || !(target.getDepthTexture() instanceof GlTexture depth)
                || target.width < 1 || target.height < 1
                || (RenderSystem.outputColorTextureOverride != null && RenderSystem.outputColorTextureOverride != color)
                || (RenderSystem.outputDepthTextureOverride != null
                    && RenderSystem.outputDepthTextureOverride != target.getDepthTextureView())) {
            return false;
        }

        float slope = frame.sunX / frame.sunY;
        float projectedX = frame.x + Math.max(0, clouds.altitude() - frame.y) * slope;
        long now = System.nanoTime();
        try (DashGlState ignored = DashGlState.capture()) {
            allocatePrograms();
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._disableScissorTest();
            GlStateManager._disableDepthTest();
            GlStateManager._depthMask(false);
            GlStateManager._disableCull();
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_FRAMEBUFFER_SRGB);
            if (map.width() == 0 || now - updated >= MAP_UPDATE_NANOS
                    || Math.abs(projectedX - centerX) > 48 || Math.abs(frame.z - centerZ) > 48) {
                updateMap(clouds, frame.rain, slope, projectedX, frame.z);
                updated = now;
            }

            // A color-only alias keeps the sampled depth image out of the draw framebuffer.
            int framebuffer = color.getFbo(device.directStateAccess(), null);
            GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, framebuffer);
            GlStateManager._viewport(0, 0, target.width, target.height);
            GlStateManager._colorMask(true, true, true, false);
            GlStateManager._enableBlend();
            GlStateManager._blendFuncSeparate(GL33C.GL_ZERO, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                    GL33C.GL_ZERO, GL33C.GL_ONE);
            GL33C.glBlendEquationSeparate(GL33C.GL_FUNC_ADD, GL33C.GL_FUNC_ADD);

            composite.bind();
            bindTexture(0, depth.glId(), depthSampler);
            bindTexture(1, map.colorTextureId(), mapSampler);
            set(composite, "uDepth", 0);
            set(composite, "uShadowMap", 1);
            GL33C.glUniformMatrix4fv(composite.uniform("uInverseTerrainClip"), false, frame.inverseTerrainClip);
            float midHeight = clouds.thickness() * .40F;
            float windShift = clouds.windTime() - mapWind;
            // Translate into tile-local coordinates before uploading to keep fragment
            // calculations stable even near the world border.
            GL33C.glUniform2f(composite.uniform("uMapOffset"),
                    frame.x - centerX + MAP_SPAN * .5F + (clouds.altitude() - frame.y) * slope
                            + (slope - mapSlope) * midHeight - 5.1F * windShift,
                    frame.z - centerZ + MAP_SPAN * .5F - 2.4F * windShift);
            set(composite, "uInverseSpan", 1 / MAP_SPAN);
            set(composite, "uSunSlope", slope);
            set(composite, "uCloudBase", clouds.altitude() - frame.y);
            set(composite, "uCloudThickness", clouds.thickness());
            set(composite, "uStrength", .36F * smoothstep(MIN_SUN_HEIGHT, .42F, frame.sunY)
                    * smoothstep(3, 12, frame.skyLight) * (1 - frame.rain)
                    * frame.cloudVisibility * Atmosphere.customSkyOpacity());
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
            return true;
        } catch (RuntimeException error) {
            failed = true;
            map.close();
            DashClient.LOGGER.error("Dash cloud shadows could not be rendered.", error);
            return false;
        }
    }

    private void allocatePrograms() {
        if (mapShader == null) {
            mapShader = DashShader.load(SHADERS + "fullscreen.vert", SHADERS + "clouds.frag",
                    "DASH_CLOUD_SHADOW_MAP");
        }
        if (composite == null) {
            composite = DashShader.load(SHADERS + "cloud_shadow_composite.vert",
                    SHADERS + "cloud_shadow_composite.frag");
            depthSampler = sampler(GL33C.GL_NEAREST);
            mapSampler = sampler(GL33C.GL_LINEAR);
        }
    }

    private void updateMap(DashVolumetricCloudRenderer clouds, float rain, float slope, float x, float z) {
        // Texture allocation on the non-DSA path must use a unit covered by DashGlState.
        GlStateManager._activeTexture(GL33C.GL_TEXTURE0);
        map.resize(MAP_SIZE, MAP_SIZE);
        map.bind();
        GlStateManager._colorMask(true, true, true, true);
        GlStateManager._disableBlend();
        centerX = Math.round(x / BLOCKS_PER_TEXEL) * BLOCKS_PER_TEXEL;
        centerZ = Math.round(z / BLOCKS_PER_TEXEL) * BLOCKS_PER_TEXEL;
        mapSlope = slope;
        mapWind = clouds.windTime();
        mapShader.bind();
        clouds.bindDensityParameters(mapShader, rain);
        GL33C.glUniform2f(mapShader.uniform("uShadowOrigin"), centerX - MAP_SPAN * .5F, centerZ - MAP_SPAN * .5F);
        GL33C.glUniform2f(mapShader.uniform("uSunSlope"), slope, 0);
        set(mapShader, "uShadowSpan", MAP_SPAN);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    private static int sampler(int filter) {
        int sampler = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(sampler, GL33C.GL_TEXTURE_MIN_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL33C.GL_TEXTURE_MAG_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(sampler, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        return sampler;
    }

    private static void bindTexture(int unit, int texture, int sampler) {
        GlStateManager._activeTexture(GL33C.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(texture);
        GL33C.glBindSampler(unit, sampler);
    }

    private static float smoothstep(float low, float high, float value) {
        float t = Math.clamp((value - low) / (high - low), 0, 1);
        return t * t * (3 - 2 * t);
    }

    void reset() {
        map.close();
        failed = false;
    }

    @Override
    public void close() {
        reset();
        if (mapShader != null) {
            mapShader.close();
            mapShader = null;
        }
        if (composite != null) {
            composite.close();
            composite = null;
            GL33C.glDeleteSamplers(depthSampler);
            GL33C.glDeleteSamplers(mapSampler);
            depthSampler = mapSampler = 0;
        }
    }
}
