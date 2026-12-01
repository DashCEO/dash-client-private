package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

/** Owns the reusable normal-mapped surface used by the Dash scene editor. */
public final class DashMaterialManager implements AutoCloseable {
    private static final int NORMAL_SIZE = 32;
    private DashMaterial rippled;

    public DashMaterial rippled() {
        RenderSystem.assertOnRenderThread();
        if (rippled == null) {
            rippled = DashMaterial.solid().withNormalMap(createNormalTexture(), 0.65F);
        }
        return rippled;
    }

    private static int createNormalTexture() {
        int originalTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
        int unpackBuffer = GL33C.glGetInteger(GL33C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int unpackRowLength = GL33C.glGetInteger(GL33C.GL_UNPACK_ROW_LENGTH);
        int unpackSkipPixels = GL33C.glGetInteger(GL33C.GL_UNPACK_SKIP_PIXELS);
        int unpackSkipRows = GL33C.glGetInteger(GL33C.GL_UNPACK_SKIP_ROWS);
        int unpackAlignment = GL33C.glGetInteger(GL33C.GL_UNPACK_ALIGNMENT);
        int texture = GL33C.glGenTextures();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer normals = stack.malloc(NORMAL_SIZE * NORMAL_SIZE * 4);
            double period = 4 * Math.PI / NORMAL_SIZE;
            for (int y = 0; y < NORMAL_SIZE; y++) {
                for (int x = 0; x < NORMAL_SIZE; x++) {
                    double dx = 0.55 * Math.cos(x * period) * Math.sin(y * period);
                    double dy = 0.55 * Math.sin(x * period) * Math.cos(y * period);
                    double scale = 1 / Math.sqrt(1 + dx * dx + dy * dy);
                    normals.put(channel(-dx * scale)).put(channel(-dy * scale)).put(channel(scale)).put((byte) 255);
                }
            }
            GlStateManager._bindTexture(texture);
            GlStateManager._glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ROW_LENGTH, 0);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_PIXELS, 0);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_ROWS, 0);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ALIGNMENT, 4);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
            GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
            GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_RGBA8, NORMAL_SIZE, NORMAL_SIZE, 0,
                    GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, normals.flip());
            return texture;
        } catch (RuntimeException | Error failure) {
            GL33C.glDeleteTextures(texture);
            throw failure;
        } finally {
            GlStateManager._bindTexture(originalTexture);
            GlStateManager._glBindBuffer(GL33C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ROW_LENGTH, unpackRowLength);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_PIXELS, unpackSkipPixels);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_SKIP_ROWS, unpackSkipRows);
            GL33C.glPixelStorei(GL33C.GL_UNPACK_ALIGNMENT, unpackAlignment);
        }
    }

    private static byte channel(double signedValue) {
        return (byte) Math.round((signedValue * 0.5 + 0.5) * 255);
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (rippled != null) {
            GL33C.glDeleteTextures(rippled.normalTexture());
            rippled = null;
        }
    }
}
