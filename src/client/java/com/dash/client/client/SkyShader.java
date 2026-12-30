package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.dash.client.DashClient;
import com.dash.client.client.render.ShaderPackDefaults;
import com.dash.client.client.render.threed.DashGlState;
import com.dash.client.client.render.threed.DashShader;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.List;
import java.util.Properties;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.lwjgl.opengl.GL33C;

/** SkyShader's five original GLSL programs, hosted by Dash's late sky pass. */
public final class SkyShader {
    private static final RenderModuleFile CONFIG = new RenderModuleFile("sky-shader");
    private static final List<String> MODES = List.of("Fog", "Aurora", "Stars", "Plasma", "Neon");
    private static final String[] PROGRAMS = {"sky_nebula", "sky_aurora", "sky_stars", "sky_plasma", "sky_neon"};
    private static final String ROOT = "/assets/dash-client/shaders/core/";
    private static final DashShader[] programs = new DashShader[PROGRAMS.length];
    private static final boolean[] failed = new boolean[PROGRAMS.length];
    private static volatile boolean reload;
    private static long time = -1;
    private static boolean enabled;
    private static int mode, palette;
    private static int color = -13395457, neonColor1 = -65536, neonColor2 = -16711936, neonColor3 = -16776961;
    private static double speed = 1, size = 5, intensity = .01, opacity = 1;
    private static boolean manualOpacity;

    private SkyShader() {}

    static void register() {
        Properties values = CONFIG.load();
        if (read(values, false)) enabled = Boolean.parseBoolean(values.getProperty("enabled"));
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloader(DashClient.id("sky_shader"),
                (ResourceManagerReloadListener) resources -> reload = true);
    }

    public static boolean isEnabled() { return enabled; }

    static void toggle() {
        if (CONFIG.save(!enabled, settings())) {
            enabled = !enabled;
            time = -1;
        }
    }

    static void disable() { enabled = false; time = -1; }

    static void capture(Properties p) {
        p.setProperty("skyShader.mode", Integer.toString(mode));
        p.setProperty("skyShader.palette", Integer.toString(palette));
        p.setProperty("skyShader.color", Integer.toString(color));
        p.setProperty("skyShader.neon1", Integer.toString(neonColor1));
        p.setProperty("skyShader.neon2", Integer.toString(neonColor2));
        p.setProperty("skyShader.neon3", Integer.toString(neonColor3));
        p.setProperty("skyShader.speed", Double.toString(speed));
        p.setProperty("skyShader.size", Double.toString(size));
        p.setProperty("skyShader.intensity", Double.toString(intensity));
        p.setProperty("skyShader.opacity", Double.toString(opacity));
        p.setProperty("skyShader.manualOpacity", Boolean.toString(manualOpacity));
    }

    private static Properties settings() {
        Properties p = new Properties();
        capture(p);
        return p;
    }

    static boolean apply(Properties profile) { return read(profile, true); }

    private static boolean read(Properties input, boolean save) {
        Properties p = settings();
        boolean found = false;
        for (String key : p.stringPropertyNames()) {
            if (input.containsKey(key)) {
                found = true;
                p.setProperty(key, input.getProperty(key));
            }
        }
        if (!found) return true;
        try {
            int nextMode = RenderModuleFile.choice(p, "skyShader.mode", MODES.size());
            int nextPalette = RenderModuleFile.choice(p, "skyShader.palette", 4);
            int base = Integer.parseInt(p.getProperty("skyShader.color"));
            int c1 = Integer.parseInt(p.getProperty("skyShader.neon1"));
            int c2 = Integer.parseInt(p.getProperty("skyShader.neon2"));
            int c3 = Integer.parseInt(p.getProperty("skyShader.neon3"));
            double nextSpeed = RenderModuleFile.number(p, "skyShader.speed", .1, 5);
            double nextSize = RenderModuleFile.number(p, "skyShader.size", 1, 20);
            double nextIntensity = RenderModuleFile.number(p, "skyShader.intensity", .001, .05);
            double nextOpacity = RenderModuleFile.number(p, "skyShader.opacity", .3, 1);
            boolean manual = RenderModuleFile.flag(p, "skyShader.manualOpacity");
            if (save && !CONFIG.save(enabled, p)) return false;
            mode = nextMode;
            palette = nextPalette;
            color = base;
            neonColor1 = c1;
            neonColor2 = c2;
            neonColor3 = c3;
            speed = nextSpeed;
            size = nextSize;
            intensity = nextIntensity;
            opacity = nextOpacity;
            manualOpacity = manual;
            return true;
        } catch (IllegalArgumentException e) {
            DashClient.LOGGER.warn("Invalid SkyShader settings", e);
            return false;
        }
    }

    private static boolean set(String key, Number value) {
        Properties p = new Properties();
        p.setProperty("skyShader." + key, value.toString());
        if (key.equals("opacity")) p.setProperty("skyShader.manualOpacity", "true");
        return apply(p);
    }

    private static DashModuleSettings.Control color(String key, String label, java.util.function.IntSupplier value) {
        return new DashModuleSettings.Control("skyShader." + key, DashModuleSettings.Kind.COLOR, label, "",
                () -> value.getAsInt() | 0xFF000000, v -> set(key, (Number) v), List.of(), 0, 0, 0);
    }

    static void controls(List<DashModuleSettings.Control> out) {
        out.add(DashModuleSettings.choice("skyShader.mode", text("Режим", "Режим", "Mode"), "",
                () -> mode, v -> set("mode", v), MODES));
        if (mode != 4) {
            out.add(color("color", text("Колір", "Цвет", "Color"), () -> color));
        } else {
            out.add(DashModuleSettings.choice("skyShader.palette", text("Палітра неону", "Палитра неона", "Neon palette"),
                    "", () -> palette, v -> set("palette", v), List.of("RGB", text("Темні", "Тёмные", "Dark"),
                            text("Світлі", "Светлые", "Light"), text("Власні", "Свои", "Custom"))));
            if (palette == 3) {
                out.add(color("neon1", text("Неон 1", "Неон 1", "Neon 1"), () -> neonColor1));
                out.add(color("neon2", text("Неон 2", "Неон 2", "Neon 2"), () -> neonColor2));
                out.add(color("neon3", text("Неон 3", "Неон 3", "Neon 3"), () -> neonColor3));
            }
        }
        out.add(DashModuleSettings.slider("skyShader.speed", text("Швидкість", "Скорость", "Speed"), "",
                () -> speed, v -> set("speed", v), .1, 5, .1));
        out.add(DashModuleSettings.slider("skyShader.size", text("Розмір", "Размер", "Size"), "",
                () -> size, v -> set("size", v), 1, 20, .5));
        out.add(DashModuleSettings.slider("skyShader.intensity", text("Інтенсивність", "Интенсивность", "Intensity"),
                "", () -> intensity, v -> set("intensity", v), .001, .05, .001));
        out.add(DashModuleSettings.slider("skyShader.opacity", text("Непрозорість", "Непрозрачность", "Opacity"),
                "", () -> opacity(ShaderPackDefaults.active()), v -> set("opacity", v), .3, 1, .05));
    }

    static float opacity(boolean pack) { return manualOpacity ? (float) opacity : pack ? .5F : 1F; }

    public static void release() {
        reload = false;
        time = -1;
        for (int i = 0; i < programs.length; i++) {
            if (programs[i] != null) programs[i].close();
            programs[i] = null;
            failed[i] = false;
        }
    }

    /** The 1.21.11 sky framebuffer is shared with terrain. Only touch the far plane. */
    public static void draw(int vao, boolean pack, float fov) {
        if (reload) release();
        Minecraft client = Minecraft.getInstance();
        if (!enabled || SaveMode.isPaused() || failed[mode] || client.player == null || client.level == null
                || !(RenderSystem.getDevice() instanceof GlDevice device)) return;
        var target = client.getMainRenderTarget();
        if (!(target.getColorTextureView() instanceof GlTextureView view) || target.getDepthTexture() == null
                || target.width < 1 || target.height < 1) return;
        if (time < 0) time = System.nanoTime();
        try (DashGlState ignored = DashGlState.capture()) {
            if (programs[mode] == null) {
                String path = ROOT + PROGRAMS[mode];
                programs[mode] = DashShader.load(path + ".vsh", path + ".fsh");
            }
            var shader = programs[mode];
            GlStateManager._glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER,
                    view.getFbo(device.directStateAccess(), target.getDepthTexture()));
            GlStateManager._viewport(0, 0, target.width, target.height);
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._disableScissorTest();
            GlStateManager._disableCull();
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL33C.GL_EQUAL);
            GlStateManager._depthMask(false);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_FRAMEBUFFER_SRGB);
            GlStateManager._colorMask(true, true, true, false);
            GlStateManager._enableBlend();
            GlStateManager._blendFuncSeparate(GL33C.GL_SRC_ALPHA, GL33C.GL_ONE_MINUS_SRC_ALPHA, GL33C.GL_ONE, GL33C.GL_ZERO);
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            shader.bind();
            GL33C.glUniform1f(shader.uniform("uTime"), (System.nanoTime() - time) * 1e-9f);
            GL33C.glUniform2f(shader.uniform("uResolution"), target.width, target.height);
            rgb(shader, "uColor", color);
            GL33C.glUniform1f(shader.uniform("uAlpha"), opacity(pack));
            GL33C.glUniform1f(shader.uniform("uSpeed"), (float) speed);
            GL33C.glUniform1f(shader.uniform("uScale"), (float) size);
            GL33C.glUniform1f(shader.uniform("uIntensity"), (float) intensity);
            GL33C.glUniform1f(shader.uniform("uFov"), fov);
            GL33C.glUniform1f(shader.uniform("FogEnd"), 1F);

            var camera = client.gameRenderer.getMainCamera();
            float yaw = (float) Math.toRadians(-camera.yRot());
            float pitch = (float) Math.toRadians(-camera.xRot());
            float cy = (float) Math.cos(yaw), sy = (float) Math.sin(yaw);
            float cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
            GL33C.glUniform3f(shader.uniform("uCamRight"), cy, 0, -sy);
            GL33C.glUniform3f(shader.uniform("uCamUp"), sy * sp, cp, cy * sp);
            GL33C.glUniform3f(shader.uniform("uCamForward"), -sy * cp, sp, -cy * cp);
            if (mode == 4) {
                switch (palette) {
                    case 1 -> gray(shader, .1F, .25F, .45F);
                    case 2 -> gray(shader, .8F, .95F, 1F);
                    case 3 -> {
                        rgb(shader, "uColor1", neonColor1);
                        rgb(shader, "uColor2", neonColor2);
                        rgb(shader, "uColor3", neonColor3);
                    }
                    default -> {
                        rgb(shader, "uColor1", 0xFF0000);
                        rgb(shader, "uColor2", 0x00FF00);
                        rgb(shader, "uColor3", 0x0000FF);
                    }
                }
            }
            GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
        } catch (RuntimeException e) {
            failed[mode] = true;
            DashClient.LOGGER.error("SkyShader {} unavailable until resource reload", PROGRAMS[mode], e);
        }
    }

    private static void gray(DashShader shader, float a, float b, float c) {
        GL33C.glUniform3f(shader.uniform("uColor1"), a, a, a);
        GL33C.glUniform3f(shader.uniform("uColor2"), b, b, b);
        GL33C.glUniform3f(shader.uniform("uColor3"), c, c, c);
    }

    private static void rgb(DashShader shader, String name, int value) {
        GL33C.glUniform3f(shader.uniform(name), (value >> 16 & 255) / 255F,
                (value >> 8 & 255) / 255F, (value & 255) / 255F);
    }
}
