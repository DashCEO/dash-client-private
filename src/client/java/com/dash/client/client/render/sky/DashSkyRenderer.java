package com.dash.client.client.render.sky;

import com.dash.client.DashClient;
import com.dash.client.client.SaveMode;
import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.DashGraphicsSettings.Values;
import com.dash.client.client.render.threed.DashGlState;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.SkyRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL33C;

/** Draws one isolated sky pass in Minecraft's frame graph before the terrain pass. */
public final class DashSkyRenderer {
    static final String SHADERS = "/assets/dash-client/shaders/sky/";
    private static final Matrix4f INVERSE = new Matrix4f();
    private static final Frame FRAME = new Frame();
    private static final DashVolumetricCloudRenderer CLOUDS = new DashVolumetricCloudRenderer();
    private static final DashAtmosphereRenderer ATMOSPHERE = new DashAtmosphereRenderer();
    private static Values settings;
    private static boolean drawnSky;
    private static boolean drawnClouds;
    private static boolean failed;
    private static int vao;

    private DashSkyRenderer() {}

    public static boolean isRequested(ClientLevel level) {
        return level != null && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD
                && DashGraphicsSettings.current().sky() && !SaveMode.isPaused()
                && RenderSystem.isOnRenderThread() && RenderSystem.getDevice() instanceof GlDevice;
    }

    public static void beginFrame(ClientLevel level, Camera camera, Matrix4fc view, Matrix4fc projection,
                                  float partialTick, boolean skyAllowed) {
        drawnSky = false;
        drawnClouds = false;
        settings = null;
        if (!DashGraphicsSettings.current().sky()) {
            failed = false;
        }
        if (!skyAllowed || failed || !isRequested(level) || camera.getFluidInCamera() != FogType.NONE) {
            CLOUDS.releaseTarget();
            return;
        }
        settings = DashGraphicsSettings.current();
        if (!settings.clouds()) {
            CLOUDS.releaseTarget();
        }
        var eye = camera.position();
        FRAME.x = (float) eye.x;
        FRAME.y = (float) eye.y;
        FRAME.z = (float) eye.z;
        FRAME.time = ((level.getGameTime() % 1_000_000L) + partialTick) * .05F;
        INVERSE.set(projection).invert().get(FRAME.inverseProjection);
        INVERSE.set(view).invert().get(FRAME.inverseView);
    }

    public static boolean prepared() {
        return settings != null;
    }

    public static boolean skyRenderedThisFrame() {
        return drawnSky;
    }

    public static boolean cloudsRenderedThisFrame() {
        return drawnClouds;
    }

    public static int cloudBufferWidth() {
        return CLOUDS.width();
    }

    public static int cloudBufferHeight() {
        return CLOUDS.height();
    }

    /** Returns false without taking ownership of Minecraft's normal sky when unavailable. */
    public static boolean render(SkyRenderState vanilla) {
        if (settings == null || vanilla.skybox != DimensionType.Skybox.OVERWORLD
                || !(RenderSystem.getDevice() instanceof GlDevice device)) {
            return false;
        }
        var target = Minecraft.getInstance().getMainRenderTarget();
        if (!(target.getColorTextureView() instanceof GlTextureView view)
                || target.width < 1 || target.height < 1) {
            return false;
        }
        // Vanilla rotates the upward sun quad about X, then about Y by -90 degrees.
        FRAME.sunX = -(float) Math.sin(vanilla.sunAngle);
        FRAME.sunY = (float) Math.cos(vanilla.sunAngle);
        FRAME.rain = Math.clamp(1.0F - vanilla.rainBrightness, 0.0F, 1.0F);
        try (DashGlState ignored = DashGlState.capture()) {
            if (vao == 0) {
                vao = GL33C.glGenVertexArrays();
            }
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._disableScissorTest();
            GlStateManager._disableDepthTest();
            GlStateManager._depthMask(false);
            GlStateManager._disableBlend();
            GlStateManager._disableCull();
            GlStateManager._colorMask(true, true, true, true);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_FRAMEBUFFER_SRGB);

            int cloudsTexture = settings.clouds()
                    ? CLOUDS.render(FRAME, settings, target.width, target.height) : 0;
            int liveFramebuffer = view.getFbo(device.directStateAccess(), target.getDepthTexture());
            GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, liveFramebuffer);
            GlStateManager._viewport(0, 0, target.width, target.height);
            ATMOSPHERE.render(FRAME, settings, cloudsTexture);
            drawnClouds = cloudsTexture != 0;
            drawnSky = true;
            return true;
        } catch (RuntimeException error) {
            failed = true;
            DashClient.LOGGER.error("Dash sky rendering failed. Restoring Minecraft's sky pass.", error);
            return false;
        }
    }

    public static void resetWorld() {
        settings = null;
        drawnSky = false;
        drawnClouds = false;
        failed = false;
        CLOUDS.resetWorld();
        ATMOSPHERE.resetWorld();
    }

    public static void shutdown() {
        resetWorld();
        CLOUDS.close();
        ATMOSPHERE.close();
        if (vao != 0) {
            GL33C.glDeleteVertexArrays(vao);
            vao = 0;
        }
    }

    static void set(DashShader shader, String name, float value) {
        GL33C.glUniform1f(shader.uniform(name), value);
    }

    static void set(DashShader shader, String name, int value) {
        GL33C.glUniform1i(shader.uniform(name), value);
    }

    static final class Frame {
        final float[] inverseProjection = new float[16];
        final float[] inverseView = new float[16];
        float x, y, z, time, rain, sunX, sunY;

        void bind(DashShader shader) {
            shader.bind();
            GL33C.glUniformMatrix4fv(shader.uniform("uInverseProjection"), false, inverseProjection);
            GL33C.glUniformMatrix4fv(shader.uniform("uInverseView"), false, inverseView);
            GL33C.glUniform3f(shader.uniform("uSunDirection"), sunX, sunY, 0);
            set(shader, "uTime", time);
            set(shader, "uCameraHeight", y);
            set(shader, "uRain", rain);
        }
    }
}
