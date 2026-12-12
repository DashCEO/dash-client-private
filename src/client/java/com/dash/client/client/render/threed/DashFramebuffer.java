package com.dash.client.client.render.threed;

import com.dash.client.DashClient;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/** Owns a Minecraft-managed offscreen color texture and optional depth texture. */
public final class DashFramebuffer implements AutoCloseable {
    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private final String label;
    private final boolean depth;
    private final Identifier textureId = DashClient.id("framebuffer/" + NEXT_ID.incrementAndGet());
    private TextureTarget target;
    private int framebuffer;

    public DashFramebuffer(String label, boolean depth) {
        this.label = Objects.requireNonNull(label);
        this.depth = depth;
    }

    public void resize(int width, int height) {
        RenderSystem.assertOnRenderThread();
        if (target != null && target.width == width && target.height == height) {
            return;
        }
        if (!(RenderSystem.getDevice() instanceof GlDevice device)) {
            throw new IllegalStateException("Dash framebuffers require the Minecraft OpenGL backend.");
        }
        int maxSize = device.getMaxTextureSize();
        if (width <= 0 || height <= 0 || width > maxSize || height > maxSize) {
            throw new IllegalArgumentException("Invalid framebuffer size: " + width + " x " + height);
        }

        TextureTarget replacement = new TextureTarget(label, width, height, depth);
        try {
            int handle = ((GlTextureView) replacement.getColorTextureView()).getFbo(
                    device.directStateAccess(), replacement.getDepthTexture());
            var textureManager = Minecraft.getInstance().getTextureManager();
            textureManager.register(textureId, new FramebufferTexture(replacement));
            if (target != null) {
                target.destroyBuffers();
            }
            target = replacement;
            framebuffer = handle;
        } catch (RuntimeException | Error failure) {
            replacement.destroyBuffers();
            throw failure;
        }
    }

    public void bind() {
        RenderSystem.assertOnRenderThread();
        TextureTarget current = requireTarget();
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        GlStateManager._viewport(0, 0, current.width, current.height);
    }

    /** Clears the bound target to premultiplied RGBA and resets its depth buffer. */
    public void clear(float red, float green, float blue, float alpha) {
        bind();
        GlStateManager._disableScissorTest();
        GlStateManager._colorMask(true, true, true, true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, stack.floats(red * alpha, green * alpha, blue * alpha, alpha));
            if (depth) {
                GlStateManager._depthMask(true);
                GL30.glClearBufferfv(GL11.GL_DEPTH, 0, stack.floats(1.0F));
            }
        }
    }

    public int width() {
        return target == null ? 0 : target.width;
    }

    public int height() {
        return target == null ? 0 : target.height;
    }

    public GpuTextureView colorView() {
        return requireTarget().getColorTextureView();
    }

    public GpuTextureView depthView() {
        return requireTarget().getDepthTextureView();
    }

    public int colorTextureId() {
        return ((GlTexture) requireTarget().getColorTexture()).glId();
    }

    /** Queues compositing with Minecraft's normal GUI ordering and active scissor. */
    public void blit(GuiGraphics graphics, int x, int y, int width, int height) {
        TextureTarget current = requireTarget();
        blitRegion(graphics, x, y, width, height, 0, 0, current.width, current.height);
    }

    /** Source coordinates are in physical pixels from the top-left of this target. */
    public void blitRegion(GuiGraphics graphics, int x, int y, int width, int height,
                           int left, int top, int sourceWidth, int sourceHeight) {
        TextureTarget current = requireTarget();
        if (width <= 0 || height <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
            return;
        }
        graphics.blit(RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA, textureId,
                x, y, left, current.height - top, width, height, sourceWidth, -sourceHeight,
                current.width, current.height);
    }

    @Override
    public void close() {
        if (target != null) {
            RenderSystem.assertOnRenderThread();
            Minecraft.getInstance().getTextureManager().release(textureId);
            target.destroyBuffers();
            target = null;
            framebuffer = 0;
        }
    }

    private TextureTarget requireTarget() {
        if (target == null) {
            throw new IllegalStateException("Resize the Dash framebuffer before use.");
        }
        return target;
    }

    private static final class FramebufferTexture extends AbstractTexture {
        private FramebufferTexture(TextureTarget target) {
            texture = target.getColorTexture();
            textureView = target.getColorTextureView();
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }

        @Override
        public void close() {
            // TextureTarget owns the GPU texture and view.
        }
    }
}
