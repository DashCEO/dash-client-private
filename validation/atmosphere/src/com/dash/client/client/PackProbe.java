package com.dash.client.client;

import com.dash.client.client.render.sky.DashSkyRenderer;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Locale;
import net.minecraft.client.Minecraft;

import static org.lwjgl.opengl.GL33C.*;

/** Test-only readback around one final sky pass. No readback code ships in the mod. */
public final class PackProbe {
    private static String request, completed;
    private static int[] before, after;
    private static float[] depth;

    public static void arm(String stage) { request = stage; }
    public static boolean finished(String stage) { return stage.equals(completed); }

    public static void sample(boolean second) {
        if (request == null) return;
        var target = Minecraft.getInstance().getMainRenderTarget();
        var device = (GlDevice) RenderSystem.getDevice();
        var color = (GlTextureView) target.getColorTextureView();
        int fbo = color.getFbo(device.directStateAccess(), target.getDepthTexture());
        int width = target.width, height = target.height, pixels = width * height;
        if (depth == null || depth.length != pixels) {
            depth = new float[pixels];
            before = new int[pixels];
            after = new int[pixels];
        }
        int read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
            if (!second) glReadPixels(0, 0, width, height, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, second ? after : before);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
        }
        if (!second) return;
        if (!DashSkyRenderer.shaderPackActive() || DashSkyRenderer.cloudsRenderedThisFrame()
                || DashSkyRenderer.cloudShadowsRenderedThisFrame() || DashSkyRenderer.cloudBufferWidth() != 0)
            throw new AssertionError("Duplicate cloud renderer in " + request);
        int changedSky = 0, sky = 0, terrain = 0, changedTerrain = 0, alphaChanged = 0;
        double a = 0, b = 0, aa = 0, ab = 0, bb = 0;
        for (int i = 0; i < pixels; ++i) {
            int src = before[i], dst = after[i];
            if (((src ^ dst) & 0xff000000) != 0) ++alphaChanged;
            if (depth[i] < 1F) {
                ++terrain;
                if (src != dst) ++changedTerrain;
                continue;
            }
            ++sky;
            if (src != dst) ++changedSky;
            double x = (src & 255) + 2 * ((src >>> 8) & 255) + ((src >>> 16) & 255);
            double y = (dst & 255) + 2 * ((dst >>> 8) & 255) + ((dst >>> 16) & 255);
            a += x; b += y; aa += x*x; ab += x*y; bb += y*y;
        }
        double corr = (sky * ab - a*b) / Math.sqrt(Math.max(1, (sky * aa - a*a) * (sky * bb - b*b)));
        System.out.printf(Locale.ROOT, "WET PACK %s changedSky=%d/%d changedGeometry=%d/%d alphaChanged=%d lumaCorrelation=%.4f%n",
                request, changedSky, sky, changedTerrain, terrain, alphaChanged, corr);
        boolean off = request.equals("FINISH") || request.equals("DRY");
        if (sky < 256 || terrain < 256 || alphaChanged != 0 || changedTerrain != 0 ||
                (off ? changedSky != 0 : changedSky < sky / 20))
            throw new AssertionError("Sky isolation failed " + request);
        completed = request;
        request = null;
    }
}
