package com.dash.client.client;

import com.dash.client.DashClient;
import com.dash.client.client.render.DashGraphicsSettings;
import com.dash.client.client.render.threed.DashFramebuffer;
import com.dash.client.client.render.threed.DashGlState;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.opengl.GL33C;

/** World-space visual passes sharing the same camera sample, snapshot, samplers and GL scope. */
public final class DashVisualEffects {
    private static final String SHADERS = "/assets/dash-client/shaders/ported/";
    private static final DashFramebuffer snapshot = new DashFramebuffer("Dash visual scene snapshot", false);
    private static final Matrix4f view = new Matrix4f();
    private static final Matrix4f projection = new Matrix4f();
    private static final Matrix4f previousView = new Matrix4f();
    private static final Matrix4f previousProjection = new Matrix4f();
    private static final Matrix4f inverse = new Matrix4f();
    private static final Vector3f position = new Vector3f();
    private static final Vector3f previousPosition = new Vector3f();
    private static final float[] matrixData = new float[16];
    private static DashShader circleShader;
    private static DashShader waveShader;
    private static DashShader blurShader;
    private static DashShader wetShader;
    private static boolean wetFailed;
    private static boolean wetThisFrame;
    private static boolean wetRendered;
    private static float sunAngle;
    private static float skyExposure, rain, wetTime;
    private static final Vector3f surfaceOrigin = new Vector3f();
    private static ClientLevel level;
    private static int vao;
    private static int linearSampler;
    private static int nearestSampler;
    private static int frameWidth;
    private static int frameHeight;
    private static boolean registered;
    private static boolean frameReady;
    private static boolean historyReady;
    private static boolean blurThisFrame;
    private static boolean failed;
    private static volatile boolean reload;
    private static long lastFrame;
    private static long refreshChecked;
    private static long refreshPeriod = 16_666_666L;
    private static float refreshScale = 1;

    private DashVisualEffects() {}

    static void register() {
        if (registered) return;
        registered = true;
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloader(DashClient.id("ported_visual_effects"),
                (ResourceManagerReloadListener) resources -> reload = true);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            com.dash.client.client.render.PackWorldOverlays.close();
            if (DashRenderManager.ownsCurrentContext(client)) close();
            else resetHistory();
        });
    }

    public static void beginFrame(ClientLevel currentLevel, Camera camera, Matrix4fc modelView, Matrix4fc proj,
                                  float partialTick) {
        Minecraft client = Minecraft.getInstance();
        frameReady = false;
        wetRendered = false;
        wetThisFrame = Atmosphere.wetWorld() && currentLevel != null && camera != null
                && camera.isInitialized() && !SaveMode.isPaused()
                && currentLevel.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD
                && camera.getFluidInCamera() == FogType.NONE;
        if (currentLevel == null || camera == null || !camera.isInitialized() || SaveMode.isPaused()
                || (!wetThisFrame && !JumpCircles.isEnabled() && !MotionBlur.isEnabled())
                || !(RenderSystem.getDevice() instanceof GlDevice)) {
            if (currentLevel == null || SaveMode.isPaused()) level = null;
            resetHistory();
            if (!JumpCircles.ACTIVE.isEmpty()) JumpCircles.reset();
            return;
        }
        if (level != currentLevel) {
            boolean changedWorld = level != null;
            level = currentLevel;
            resetHistory();
            if (changedWorld) JumpCircles.reset();
        }
        long now = System.nanoTime();
        long elapsed = now - lastFrame;
        lastFrame = now;
        var eye = camera.position();
        if (wetThisFrame) {
            sunAngle = (float) Math.PI;
            // Keep sub-block precision near the world border. Wet noise has a 256-block period.
            surfaceOrigin.set((float) (eye.x % 256), (float) (eye.y % 256), (float) (eye.z % 256));
            skyExposure = currentLevel.getBrightness(LightLayer.SKY, camera.blockPosition()) / 15F;
            rain = currentLevel.getRainLevel(partialTick);
            wetTime = ((currentLevel.getGameTime() & 8191L) + partialTick) * .05F;
        }
        previousView.set(view);
        previousProjection.set(projection);
        previousPosition.set(position);
        view.set(modelView);
        projection.set(proj);
        position.set((float) (eye.x % 30000), (float) (eye.y % 30000), (float) (eye.z % 30000));
        int width = client.getMainRenderTarget().width;
        int height = client.getMainRenderTarget().height;
        blurThisFrame = historyReady && MotionBlur.requested() && elapsed > 0 && elapsed < 250_000_000L
                && width == frameWidth && height == frameHeight && position.distanceSquared(previousPosition) <= 16;
        frameWidth = width;
        frameHeight = height;
        historyReady = MotionBlur.requested();
        if (blurThisFrame && MotionBlur.settings().refreshCompensation()) {
            if (now - refreshChecked > 1_000_000_000L) {
                long monitor = GLFW.glfwGetPrimaryMonitor();
                GLFWVidMode mode = monitor == 0 ? null : GLFW.glfwGetVideoMode(monitor);
                int refresh = mode == null || mode.refreshRate() <= 0 ? 60 : mode.refreshRate();
                refreshPeriod = 1_000_000_000L / refresh;
                refreshChecked = now;
            }
            refreshScale = Math.clamp((float) refreshPeriod / elapsed, 1, 8);
        } else {
            refreshScale = 1;
        }
        frameReady = width > 0 && height > 0;
    }

    public static void renderFrame() {
        if (reload) {
            reload = false;
            close();
            failed = false;
        }
        Minecraft client = Minecraft.getInstance();
        if (!frameReady || failed || client.level != level || SaveMode.isPaused()
                || !(RenderSystem.getDevice() instanceof GlDevice device)) return;
        var target = client.getMainRenderTarget();
        if (!(target.getColorTextureView() instanceof GlTextureView color)
                || !(target.getDepthTexture() instanceof GlTexture depth)
                || RenderSystem.outputColorTextureOverride != null
                && RenderSystem.outputColorTextureOverride != color
                || RenderSystem.outputDepthTextureOverride != null
                && RenderSystem.outputDepthTextureOverride != target.getDepthTextureView()) return;
        long now = System.nanoTime();
        for (int i = JumpCircles.ACTIVE.size() - 1; i >= 0; i--) {
            if (JumpCircles.ACTIVE.get(i).expired(now)) JumpCircles.ACTIVE.remove(i);
        }
        boolean wet = wetThisFrame && !wetFailed && Atmosphere.wetWorld();
        if (JumpCircles.ACTIVE.isEmpty() && !blurThisFrame && !wet) return;

        try (var ignored = DashGlState.capture()) {
            allocate();
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._disableScissorTest();
            GlStateManager._disableCull();
            GlStateManager._depthMask(false);
            GlStateManager._colorMask(true, true, true, true);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_FRAMEBUFFER_SRGB);
            GL33C.glBlendEquationSeparate(GL33C.GL_FUNC_ADD, GL33C.GL_FUNC_ADD);
            if (wet) {
                try {
                    drawWetWorld(device, color, depth);
                } catch (RuntimeException error) {
                    wetFailed = true;
                    DashClient.LOGGER.error("Wet World disabled until resource reload", error);
                }
            }
            if (JumpCircles.isEnabled() && !JumpCircles.ACTIVE.isEmpty()) {
                int mainFbo = color.getFbo(device.directStateAccess(), target.getDepthTexture());
                GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, mainFbo);
                GlStateManager._viewport(0, 0, target.width, target.height);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL33C.GL_LEQUAL);
                GlStateManager._enableBlend();
                drawJumps(device, color, now, mainFbo);
            }
            if (blurThisFrame) drawBlur(device, color, depth);
        } catch (RuntimeException error) {
            failed = true;
            resetHistory();
            DashClient.LOGGER.error("Dash jump-circle or motion-blur pass failed", error);
        }
    }

    private static void drawJumps(GlDevice device, GlTextureView color, long now, int mainFbo) {
        var settings = JumpCircles.settings();
        for (var effect : JumpCircles.ACTIVE) {
            float progress = effect.progress(now);
            float radius;
            DashShader shader;
            if (effect.wave()) {
                float fade = JumpCircles.waveFade(progress);
                if (effect.strength() <= .001F || fade <= .003F) continue;
                if (waveShader == null) waveShader = DashShader.load(SHADERS + "jump_quad.vert", SHADERS + "jump_wave.frag");
                copyScene(device, color);
                GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, mainFbo);
                GlStateManager._viewport(0, 0, frameWidth, frameHeight);
                shader = waveShader;
                shader.bind();
                bindTexture(0, snapshot.colorTextureId(), linearSampler);
                GL33C.glUniform1i(shader.uniform("SceneSampler"), 0);
                GL33C.glUniform1f(shader.uniform("uProgress"), JumpCircles.ease(progress));
                GL33C.glUniform1f(shader.uniform("uStrength"), effect.strength());
                GL33C.glUniform1f(shader.uniform("uFade"), fade);
                tint(shader, "uCrestColor", settings.color());
                GlStateManager._blendFuncSeparate(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                        GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA);
                radius = effect.maxRadius();
            } else {
                if (settings.radius() <= 0) continue;
                if (circleShader == null) circleShader = DashShader.load(SHADERS + "jump_quad.vert", SHADERS + "jump_circle.frag");
                shader = circleShader;
                shader.bind();
                GL33C.glUniform1f(shader.uniform("uTime"), (now % 1_000_000_000_000L) / 1_000_000_000F);
                GL33C.glUniform1f(shader.uniform("uAlpha"), 1 - progress);
                tint(shader, "uTint", settings.color());
                GlStateManager._blendFuncSeparate(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE, GL33C.GL_ZERO, GL33C.GL_ONE);
                radius = (float) settings.radius() * JumpCircles.ease(progress);
            }
            var eye = Minecraft.getInstance().gameRenderer.getMainCamera().position();
            GL33C.glUniform3f(shader.uniform("uOrigin"), (float) (effect.pos().x - eye.x),
                    (float) (effect.pos().y - eye.y) + (effect.wave() ? .03F : .04F), (float) (effect.pos().z - eye.z));
            GL33C.glUniform1f(shader.uniform("uRadius"), radius);
            matrix(shader, "ModelViewMat", view);
            matrix(shader, "ProjMat", projection);
            GL33C.glDrawArrays(GL33C.GL_TRIANGLE_STRIP, 0, 4);
        }
    }

    /** Port of the supplied WetWorldPipeline. The depth attachment remains read-only:
     *  a color-only draw FBO lets us sample it without allocating or copying a second depth texture. */
    private static void drawWetWorld(GlDevice device, GlTextureView color, GlTexture depth) {
        if (!projection.isFinite() || !view.isFinite() || Math.abs(projection.determinant()) < 1e-9F) return;
        if (wetShader == null) wetShader = DashShader.load(SHADERS + "wet_world.vsh", SHADERS + "wet_world.fsh");
        beginScenePass(device, color, depth, wetShader);
        matrix(wetShader, "uProjection", projection);
        matrix(wetShader, "uInvProjection", inverse.set(projection).invert());
        matrix(wetShader, "uViewRot", inverse.set(view).invert());
        GL33C.glUniform1i(wetShader.uniform("Sampler0"), 0);
        GL33C.glUniform1i(wetShader.uniform("Sampler1"), 1);
        GL33C.glUniform4f(wetShader.uniform("uCameraPos"), surfaceOrigin.x, surfaceOrigin.y,
                surfaceOrigin.z, skyExposure);
        GL33C.glUniform2f(wetShader.uniform("uScreen"), frameWidth, frameHeight);
        float quality = DashGraphicsSettings.current().geometryQuality().ordinal();
        if ((long) frameWidth * frameHeight > 2_100_000) quality = Math.min(quality, 1F);
        float fogEnd = Math.clamp(Minecraft.getInstance().options.getEffectiveRenderDistance() * 16F, 16F, 64F);
        float dawn = Atmosphere.sunriseWeight(), night = Atmosphere.midnightWeight();
        float angle = sunAngle;
        GL33C.glUniform4f(wetShader.uniform("uSky"), -(float) Math.sin(angle), (float) Math.cos(angle), dawn, night);
        GL33C.glUniform4f(wetShader.uniform("uParams"), .70F, .24F, wetTime, fogEnd);
        GL33C.glUniform2f(wetShader.uniform("uQualityParams"), quality, rain);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 6);
        wetRendered = true;
    }

    static boolean wetRenderedThisFrame() { return wetRendered; }

    public static void captureSun(float radians) {
        if (wetThisFrame && Float.isFinite(radians)) sunAngle = radians;
    }

    private static void beginScenePass(GlDevice device, GlTextureView color, GlTexture depth, DashShader shader) {
        copyScene(device, color);
        // Sampling the main depth texture requires a color-only draw alias.
        GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER, color.getFbo(device.directStateAccess(), null));
        GlStateManager._viewport(0, 0, frameWidth, frameHeight);
        GlStateManager._disableDepthTest();
        GlStateManager._disableBlend();
        shader.bind();
        bindTexture(0, snapshot.colorTextureId(), linearSampler);
        bindTexture(1, depth.glId(), nearestSampler);
    }

    private static void drawBlur(GlDevice device, GlTextureView color, GlTexture depth) {
        if (blurShader == null) blurShader = DashShader.load(SHADERS + "fullscreen.vert", SHADERS + "motion_blur.frag");
        beginScenePass(device, color, depth, blurShader);
        GL33C.glUniform1i(blurShader.uniform("MainSampler"), 0);
        GL33C.glUniform1i(blurShader.uniform("MainDepthSampler"), 1);
        matrix(blurShader, "MvInverse", inverse.set(view).invert());
        matrix(blurShader, "ProjInverse", inverse.set(projection).invert());
        matrix(blurShader, "PrevModelView", previousView);
        matrix(blurShader, "PrevProjection", previousProjection);
        GL33C.glUniform3f(blurShader.uniform("CameraPos"), position.x, position.y, position.z);
        GL33C.glUniform3f(blurShader.uniform("PrevCameraPos"), previousPosition.x, previousPosition.y, previousPosition.z);
        var settings = MotionBlur.settings();
        GL33C.glUniform1f(blurShader.uniform("Strength"), (float) settings.strength() * refreshScale);
        GL33C.glUniform1i(blurShader.uniform("Samples"), settings.samples());
        GL33C.glUniform1i(blurShader.uniform("Centered"), settings.centered() ? 1 : 0);
        GL33C.glUniform1i(blurShader.uniform("UseDepth"), settings.depth() ? 1 : 0);
        GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
    }

    private static void copyScene(GlDevice device, GlTextureView color) {
        GlStateManager._activeTexture(GL33C.GL_TEXTURE0);
        snapshot.resize(frameWidth, frameHeight);
        snapshot.bind();
        GlStateManager._glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, color.getFbo(device.directStateAccess(), null));
        GL33C.glBlitFramebuffer(0, 0, frameWidth, frameHeight, 0, 0, frameWidth, frameHeight,
                GL33C.GL_COLOR_BUFFER_BIT, GL33C.GL_NEAREST);
    }

    private static void matrix(DashShader shader, String name, Matrix4fc value) {
        value.get(matrixData);
        GL33C.glUniformMatrix4fv(shader.uniform(name), false, matrixData);
    }

    private static void tint(DashShader shader, String name, int color) {
        GL33C.glUniform3f(shader.uniform(name), ((color >>> 16) & 255) / 255F,
                ((color >>> 8) & 255) / 255F, (color & 255) / 255F);
    }

    private static void bindTexture(int unit, int texture, int sampler) {
        GlStateManager._activeTexture(GL33C.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(texture);
        GL33C.glBindSampler(unit, sampler);
    }

    private static void allocate() {
        if (vao == 0) vao = GL33C.glGenVertexArrays();
        if (linearSampler == 0) linearSampler = sampler(GL33C.GL_LINEAR);
        if (nearestSampler == 0) nearestSampler = sampler(GL33C.GL_NEAREST);
    }

    private static int sampler(int filter) {
        int id = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(id, GL33C.GL_TEXTURE_MIN_FILTER, filter);
        GL33C.glSamplerParameteri(id, GL33C.GL_TEXTURE_MAG_FILTER, filter);
        GL33C.glSamplerParameteri(id, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(id, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_CLAMP_TO_EDGE);
        return id;
    }

    public static void resetHistory() {
        historyReady = false;
        blurThisFrame = false;
        lastFrame = 0;
    }

    static void releaseResourcesSoon() {
        reload = true;
        if (SaveMode.isPaused()) {
            level = null;
            frameReady = false;
            resetHistory();
        }
    }

    private static void close() {
        RenderSystem.assertOnRenderThread();
        resetHistory();
        snapshot.close();
        if (circleShader != null) circleShader.close();
        if (waveShader != null) waveShader.close();
        if (blurShader != null) blurShader.close();
        if (wetShader != null) wetShader.close();
        wetShader = null;
        wetFailed = false;
        circleShader = waveShader = blurShader = null;
        if (vao != 0) GL33C.glDeleteVertexArrays(vao);
        if (linearSampler != 0) GL33C.glDeleteSamplers(linearSampler);
        if (nearestSampler != 0) GL33C.glDeleteSamplers(nearestSampler);
        vao = linearSampler = nearestSampler = 0;
    }
}
