package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL33C;

import java.util.Objects;

/** Isolated scene and post-processing passes, kept separate from Minecraft's render target. */
public final class DashRenderPipeline implements AutoCloseable {
    private final DashFramebuffer scene = new DashFramebuffer("Dash 3D scene", true);
    private final DashFramebuffer output = new DashFramebuffer("Dash 3D effects", false);
    private final DashPostProcessing effects = new DashPostProcessing();
    private boolean rendering;
    private boolean closed;

    void prepare() {
        RenderSystem.assertOnRenderThread();
        if (closed) {
            throw new IllegalStateException("The render pipeline is closed");
        }
        effects.prepare();
    }

    DashFramebuffer render(int width, int height, DashPostProcessing.Settings settings, Runnable commands) {
        RenderSystem.assertOnRenderThread();
        Objects.requireNonNull(settings, "Post-processing settings");
        Objects.requireNonNull(commands, "Scene commands");
        if (rendering || closed) {
            throw new IllegalStateException("The render pipeline is active elsewhere or closed");
        }
        rendering = true;
        try (DashGlState ignored = DashGlState.capture()) {
            scene.resize(width, height);
            prepareScene();
            scene.clear(0, 0, 0, 0);
            commands.run();
            if (settings.isIdentity()) {
                return scene;
            }
            effects.apply(scene, output, settings);
            return output;
        } finally {
            rendering = false;
        }
    }

    private static void prepareScene() {
        GlStateManager._disableScissorTest();
        GlStateManager._disableCull();
        GlStateManager._enableDepthTest();
        GlStateManager._depthFunc(GL33C.GL_LEQUAL);
        GlStateManager._enableBlend();
        GL33C.glDisable(GL33C.GL_STENCIL_TEST);
        GL33C.glDisable(GL33C.GL_FRAMEBUFFER_SRGB);
        GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
        GlStateManager._blendFuncSeparate(GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA,
                GL33C.GL_ONE, GL33C.GL_ONE_MINUS_SRC_ALPHA);
        GL33C.glLineWidth(1);
    }

    boolean rendering() {
        return rendering;
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (rendering) {
            throw new IllegalStateException("Cannot close an active render pipeline");
        }
        if (!closed) {
            closed = true;
            effects.close();
            output.close();
            scene.close();
        }
    }
}
