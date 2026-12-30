package com.dash.client.client.render.sky;

import com.dash.client.DashClient;
import com.dash.client.client.SaveMode;
import com.dash.client.client.SkyShader;
import com.dash.client.client.Atmosphere;
import com.dash.client.client.render.ShaderPackDefaults;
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
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL33C;

/** Renders the native Dash sky, or grades the pack's finished sky without rebuilding it. */
public final class DashSkyRenderer {
    static final String SHADERS = "/assets/dash-client/shaders/sky/";
    private static final Matrix4f INVERSE = new Matrix4f();
    private static final Frame FRAME = new Frame();
    private static final DashVolumetricCloudRenderer CLOUDS = new DashVolumetricCloudRenderer();
    private static final DashAtmosphereRenderer ATMOSPHERE = new DashAtmosphereRenderer();
    private static final DashCloudShadowRenderer SHADOWS = new DashCloudShadowRenderer();
    private static Values settings;
    private static boolean drawnSky;
    private static boolean drawnClouds;
    private static boolean drawnShadows;
    private static boolean packActive;
    private static boolean drawPattern;
    private static float patternFov;
    private static final SkyRenderState deferredSky = new SkyRenderState();
    private static Values failedSettings;
    private static int vao;

    private DashSkyRenderer() {}

    private static boolean isRequested(ClientLevel level, Values requested) {
        return level != null && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD
                && (requested.sky() || requested.clouds() || Atmosphere.forcesCustomSky())
                && Atmosphere.customSkyOpacity() > .001F && !SaveMode.isPaused()
                && RenderSystem.isOnRenderThread() && RenderSystem.getDevice() instanceof GlDevice;
    }

    public static void beginFrame(ClientLevel level, Camera camera, Matrix4fc view, Matrix4fc projection,
                                  float partialTick, boolean skyAllowed) {
        deferredSky.reset();
        packActive = ShaderPackDefaults.active();
        drawPattern = skyAllowed && SkyShader.isEnabled() && !SaveMode.isPaused() && level != null
                && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD
                && camera.getFluidInCamera() == FogType.NONE && RenderSystem.getDevice() instanceof GlDevice;
        if (drawPattern) patternFov = (float) Math.toDegrees(2 * Math.atan(1.0 / projection.m11()));
        drawnSky = false;
        drawnClouds = false;
        drawnShadows = false;
        settings = null;
        Values requested = DashGraphicsSettings.current();
        if (failedSettings != requested) {
            failedSettings = null;
        }
        if (!skyAllowed || (packActive && !Atmosphere.forcesCustomSky())
                || failedSettings != null || !isRequested(level, requested)
                || camera.getFluidInCamera() != FogType.NONE) {
            CLOUDS.releaseTarget();
            SHADOWS.reset();
            return;
        }
        settings = requested;
        if (packActive || !settings.clouds()) {
            CLOUDS.releaseTarget();
        }
        if (!packActive && settings.clouds() && settings.shadows()) {
            FRAME.skyLight = level.getBrightness(LightLayer.SKY, camera.blockPosition());
            INVERSE.set(projection).mul(view).invert().get(FRAME.inverseTerrainClip);
        } else {
            SHADOWS.reset();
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
        return (settings != null || drawPattern) && !packActive;
    }

    public static boolean shaderPackActive() { return packActive; }

    /** Minecraft clears the live SkyRenderState before LevelRenderer returns. */
    public static void captureSky(SkyRenderState state) {
        if (!packActive || settings == null) return;
        deferredSky.skybox = state.skybox;
        deferredSky.sunAngle = state.sunAngle;
        deferredSky.rainBrightness = state.rainBrightness;
    }

    /** Leave Iris' geometry buffers alone. Explicit Dash presets use only far-plane pixels. */
    public static void finishShaderSky() {
        if (packActive && settings != null && !SaveMode.isPaused()) render(deferredSky);
        if (packActive) drawSkyPattern();
    }

    /** Vanilla clears scene depth for its late gizmo pass. Draw in the actual sky pass
     * before terrain. Iris instead retains world depth through its final composite. */
    public static void drawSkyPattern() {
        if (drawPattern) {
            drawPattern = false;
            if (vao == 0) vao = GL33C.glGenVertexArrays();
            SkyShader.draw(vao, packActive, patternFov);
        }
    }

    public static boolean usesCustomSky() {
        return settings != null && (settings.sky() || Atmosphere.forcesCustomSky());
    }

    public static boolean requiresVanillaBase() {
        return !usesCustomSky() || Atmosphere.customSkyOpacity() < .999F;
    }

    public static boolean skyRenderedThisFrame() {
        return drawnSky;
    }

    public static boolean cloudsRenderedThisFrame() {
        return drawnClouds;
    }

    public static boolean cloudShadowsRenderedThisFrame() {
        return drawnShadows;
    }

    public static void renderCloudShadows() {
        if (!packActive && drawnClouds && settings != null && settings.shadows()
                && settings.density() > 0 && settings.coverage() > 0 && FRAME.cloudVisibility > .001F) {
            drawnShadows = SHADOWS.render(FRAME, CLOUDS, vao);
        }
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
        FRAME.sampleSun(vanilla.sunAngle);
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

            int cloudsTexture = !packActive && settings.clouds() && FRAME.cloudVisibility > .001F
                    ? CLOUDS.render(FRAME, settings, target.width, target.height) : 0;
            int liveFramebuffer = view.getFbo(device.directStateAccess(), target.getDepthTexture());
            GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, liveFramebuffer);
            GlStateManager._viewport(0, 0, target.width, target.height);
            if (packActive) {
                if (target.getDepthTexture() == null) return false;
                // fullscreen.vert uses z=w, so neither terrain nor entities can be overdrawn.
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL33C.GL_EQUAL);
                GlStateManager._depthMask(false);
            }
            if (usesCustomSky()) {
                ATMOSPHERE.render(FRAME, settings, cloudsTexture);
                drawnSky = true;
            } else if (cloudsTexture != 0) {
                ATMOSPHERE.renderCloudsOverVanilla(cloudsTexture);
            }
            // Dash still owns the cloud layer when the camera cannot see its volume.
            // Its animated density continues to drive the terrain shadow pass.
            drawnClouds = !packActive && settings.clouds();
            return true;
        } catch (RuntimeException error) {
            failedSettings = settings;
            DashClient.LOGGER.error("Dash sky rendering failed. Restoring Minecraft's sky pass.", error);
            return false;
        }
    }

    public static void resetWorld() {
        packActive = false;
        drawPattern = false;
        deferredSky.reset();
        settings = null;
        FRAME.cloudSunDelta = Float.NaN;
        drawnSky = false;
        drawnClouds = false;
        drawnShadows = false;
        failedSettings = null;
        CLOUDS.resetWorld();
        ATMOSPHERE.resetWorld();
        SHADOWS.reset();
    }

    public static void shutdown() {
        resetWorld();
        SkyShader.release();
        CLOUDS.close();
        ATMOSPHERE.close();
        SHADOWS.close();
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
        static final float DAWN_X = -(float) Math.sin(Atmosphere.DAWN_ANGLE);
        static final float DAWN_Y = (float) Math.cos(Atmosphere.DAWN_ANGLE);
        final float[] inverseProjection = new float[16];
        final float[] inverseView = new float[16];
        final float[] inverseTerrainClip = new float[16];
        float x, y, z, time, rain, sunX, sunY;
        float baseSunX, baseSunY, sunrise, midnight, cloudVisibility;
        private float cloudSunDelta = Float.NaN;
        int skyLight;

        void sampleSun(float angle) {
            // Vanilla rotates the upward sun quad about X, then about Y by -90 degrees.
            baseSunX = -(float) Math.sin(angle);
            baseSunY = (float) Math.cos(angle);
            // The sky pass already fades as a whole over vanilla when switching Off.
            float opacity = Math.max(.001F, Atmosphere.customSkyOpacity());
            sunrise = Atmosphere.sunriseWeight() / opacity;
            midnight = Atmosphere.midnightWeight() / opacity;
            cloudVisibility = Atmosphere.cloudVisibility();
            float total = sunrise + midnight;
            if (total > .0001F) {
                // Interpolate on an arc below the eastern horizon, never through noon.
                float target = Atmosphere.DAWN_ANGLE - ((float) Math.PI + Atmosphere.DAWN_ANGLE) * midnight / total;
                if (total >= 1F) {
                    angle = target;
                    cloudSunDelta = Float.NaN;
                } else {
                    // Keep the same arc if the moving vanilla sun crosses the
                    // antipode of the requested direction halfway through a fade.
                    float anchor = Float.isFinite(cloudSunDelta) ? cloudSunDelta : 0;
                    cloudSunDelta = anchor + (float) Math.IEEEremainder(target - angle - anchor, Math.TAU);
                    angle += total * cloudSunDelta;
                }
                sunX = -(float) Math.sin(angle);
                sunY = (float) Math.cos(angle);
            } else {
                cloudSunDelta = Float.NaN;
                sunX = baseSunX;
                sunY = baseSunY;
            }
        }

        void bind(DashShader shader) {
            shader.bind();
            GL33C.glUniformMatrix4fv(shader.uniform("uInverseProjection"), false, inverseProjection);
            GL33C.glUniformMatrix4fv(shader.uniform("uInverseView"), false, inverseView);
            set(shader, "uTime", time);
            set(shader, "uCameraHeight", y);
            set(shader, "uRain", rain);
            GL33C.glUniform3f(shader.uniform("uAtmosphere"), Atmosphere.modeWeight(0),
                    Atmosphere.modeWeight(1), Atmosphere.modeWeight(2));
            set(shader, "uLightning", Atmosphere.modeWeight(0) > 0F ? Atmosphere.flash(System.nanoTime()) : 0F);
        }
    }
}
