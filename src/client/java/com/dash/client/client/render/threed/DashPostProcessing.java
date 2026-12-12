package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import java.util.Objects;

/** A separable blur and glow pass for premultiplied Dash render-to-texture output. */
public final class DashPostProcessing implements AutoCloseable {
    private static final String SHADERS = "/assets/dash-client/shaders/render/";

    private final DashFramebuffer horizontal = new DashFramebuffer("Dash post processing scratch", false);
    private DashShader shader;
    private int vertexArray;
    private int sampler;

    public record Settings(float blur, float glow, float exposure) {
        public static final Settings NONE = new Settings(0, 0, 1);

        public Settings {
            if (!Float.isFinite(blur) || blur < 0 || blur > 6
                    || !Float.isFinite(glow) || glow < 0 || glow > 2
                    || !Float.isFinite(exposure) || exposure <= 0) {
                throw new IllegalArgumentException("Invalid Dash post processing settings.");
            }
        }

        public boolean isIdentity() {
            return blur == 0 && glow == 0 && exposure == 1;
        }
    }

    /**
     * Draws the scene into the output texture with optional blur, glow, and exposure.
     * The calling render pass must own OpenGL state with a DashGlState scope.
     */
    public void apply(DashFramebuffer scene, DashFramebuffer output, Settings settings) {
        RenderSystem.assertOnRenderThread();
        Objects.requireNonNull(settings);
        if (scene == output) {
            throw new IllegalArgumentException("Dash post processing needs a separate output framebuffer.");
        }
        prepare();
        int width = scene.width();
        int height = scene.height();
        output.resize(width, height);
        boolean filtered = settings.blur() > 0 || settings.glow() > 0;
        if (filtered) {
            horizontal.resize(width, height);
        }

        GlStateManager._disableDepthTest();
        GlStateManager._depthMask(false);
        GlStateManager._disableCull();
        GlStateManager._disableBlend();
        GlStateManager._disableScissorTest();
        GlStateManager._colorMask(true, true, true, true);
        GL11.glDisable(GL11.GL_STENCIL_TEST);

        shader.bind();
        GlStateManager._glBindVertexArray(vertexArray);
        GL20.glUniform1i(shader.uniform("uSource"), 0);
        GL20.glUniform1i(shader.uniform("uScene"), 1);
        GL20.glUniform1f(shader.uniform("uBlur"), settings.blur());
        GL20.glUniform1f(shader.uniform("uGlow"), settings.glow());
        GL20.glUniform1f(shader.uniform("uExposure"), settings.exposure());
        float radius = Math.max(settings.blur(), settings.glow() > 0 ? 2 + settings.glow() * 2 : 0);
        bindTexture(GL13.GL_TEXTURE0, scene.colorTextureId());
        bindTexture(GL13.GL_TEXTURE1, scene.colorTextureId());

        if (filtered) {
            horizontal.bind();
            GL20.glUniform1i(shader.uniform("uMode"), 0);
            GL20.glUniform2f(shader.uniform("uStep"), radius / (3.230769F * width), 0);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            bindTexture(GL13.GL_TEXTURE0, horizontal.colorTextureId());
            output.bind();
            GL20.glUniform1i(shader.uniform("uMode"), 1);
            GL20.glUniform2f(shader.uniform("uStep"), 0, radius / (3.230769F * height));
        } else {
            output.bind();
            GL20.glUniform1i(shader.uniform("uMode"), 2);
        }
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    public void prepare() {
        RenderSystem.assertOnRenderThread();
        if (shader == null) {
            shader = DashShader.load(SHADERS + "post.vsh", SHADERS + "post.fsh");
            vertexArray = GL30.glGenVertexArrays();
            sampler = GL33.glGenSamplers();
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
    }

    private void bindTexture(int unit, int texture) {
        GlStateManager._activeTexture(unit);
        GlStateManager._bindTexture(texture);
        int slot = unit - GL13.GL_TEXTURE0;
        GL33.glBindSampler(slot, sampler);
    }

    @Override
    public void close() {
        horizontal.close();
        if (shader != null) {
            RenderSystem.assertOnRenderThread();
            shader.close();
            shader = null;
            GL30.glDeleteVertexArrays(vertexArray);
            vertexArray = 0;
            GL33.glDeleteSamplers(sampler);
            sampler = 0;
        }
    }
}
