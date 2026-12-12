package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;

/** Preserves OpenGL state across Dash passes while keeping Mojang's state cache consistent. */
public final class DashGlState implements AutoCloseable {
    private final int drawFramebuffer;
    private final int readFramebuffer;
    private final int program;
    private final int vertexArray;
    private final int arrayBuffer;
    private final int activeTexture;
    private final int firstTexture;
    private final int secondTexture;
    private final int firstSampler;
    private final int secondSampler;
    private final int[] viewport = new int[4];
    private final int[] scissorBox = new int[4];
    private final int depthFunc;
    private final boolean depthMask;
    private final boolean redMask;
    private final boolean greenMask;
    private final boolean blueMask;
    private final boolean alphaMask;
    private final boolean depthTest;
    private final boolean cull;
    private final boolean blend;
    private final boolean scissor;
    private final boolean stencil;
    private final boolean framebufferSrgb;
    private final int blendSrcRgb;
    private final int blendDstRgb;
    private final int blendSrcAlpha;
    private final int blendDstAlpha;
    private final int blendEqRgb;
    private final int blendEqAlpha;
    private final float lineWidth;
    private boolean closed;

    private DashGlState() {
        drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        vertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        firstTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        firstSampler = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        secondTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        secondSampler = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        activateTexture(activeTexture);

        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
        depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
            redMask = mask.get(0) != 0;
            greenMask = mask.get(1) != 0;
            blueMask = mask.get(2) != 0;
            alphaMask = mask.get(3) != 0;
        }
        depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        blend = GL11.glIsEnabled(GL11.GL_BLEND);
        scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
        framebufferSrgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        blendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        blendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        blendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        blendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        blendEqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        blendEqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        lineWidth = GL11.glGetFloat(GL11.GL_LINE_WIDTH);
    }

    public static DashGlState capture() {
        RenderSystem.assertOnRenderThread();
        return new DashGlState();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        restoreFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        restoreFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        GlStateManager._viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GlStateManager._scissorBox(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
        GlStateManager._depthFunc(depthFunc);
        GlStateManager._depthMask(depthMask);
        GlStateManager._colorMask(redMask, greenMask, blueMask, alphaMask);
        if (depthTest) GlStateManager._enableDepthTest(); else GlStateManager._disableDepthTest();
        if (cull) GlStateManager._enableCull(); else GlStateManager._disableCull();
        if (blend) GlStateManager._enableBlend(); else GlStateManager._disableBlend();
        if (scissor) GlStateManager._enableScissorTest(); else GlStateManager._disableScissorTest();
        if (stencil) GL11.glEnable(GL11.GL_STENCIL_TEST); else GL11.glDisable(GL11.GL_STENCIL_TEST);
        if (framebufferSrgb) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB); else GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
        GlStateManager._blendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
        GL20.glBlendEquationSeparate(blendEqRgb, blendEqAlpha);
        GL11.glLineWidth(lineWidth);
        GlStateManager._glBindVertexArray(vertexArray);
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer);
        GL20.glUseProgram(program);
        restoreTexture(0, firstTexture, firstSampler);
        restoreTexture(1, secondTexture, secondSampler);
        activateTexture(activeTexture);
    }

    private static void restoreFramebuffer(int target, int framebuffer) {
        if (GlStateManager.getFrameBuffer(target) == framebuffer) {
            // Readbacks and interop calls can bind outside of Mojang's tracked state.
            GL30.glBindFramebuffer(target, framebuffer);
        } else {
            GlStateManager._glBindFramebuffer(target, framebuffer);
        }
    }

    private static void restoreTexture(int unit, int texture, int sampler) {
        activateTexture(GL13.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(texture);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL33.glBindSampler(unit, sampler);
    }

    private static void activateTexture(int unit) {
        GlStateManager._activeTexture(unit);
        GL13.glActiveTexture(unit);
    }
}
