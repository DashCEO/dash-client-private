package com.dash.client.client.render.threed;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** Indexed P3/N3/UV2/AO1 geometry. GPU storage grows as needed and is reused between uploads. */
public final class DashMesh implements AutoCloseable {
    private static final int FLOATS_PER_VERTEX = 9;
    private static final int STRIDE = FLOATS_PER_VERTEX * Float.BYTES;
    private static final int[] EMPTY_INDICES = new int[0];

    public enum Mode {
        TRIANGLES(GL33C.GL_TRIANGLES, 3),
        LINES(GL33C.GL_LINES, 2);

        final int glMode;
        final int verticesPerPrimitive;

        Mode(int glMode, int verticesPerPrimitive) {
            this.glMode = glMode;
            this.verticesPerPrimitive = verticesPerPrimitive;
        }
    }

    private float[] positions;
    private float[] normals;
    private float[] texCoords;
    private float[] occlusion;
    private int[] indices = EMPTY_INDICES;
    private int highestIndex = -1;
    private boolean verticesDirty;
    private boolean indicesDirty;
    private boolean closed;
    private int vertexArray;
    private int vertexBuffer;
    private int indexBuffer;
    private FloatBuffer stagingVertices;
    private IntBuffer stagingIndices;

    public void update(float[] positionsXYZ, float[] normalsXYZ, float[] texCoordsUV, int[] indices) {
        updateVertices(positionsXYZ, normalsXYZ, texCoordsUV);
        updateIndices(indices);
    }

    public void updateVertices(float[] positionsXYZ, float[] normalsXYZ, float[] texCoordsUV) {
        updateVertices(positionsXYZ, normalsXYZ, texCoordsUV, null);
    }

    /**
     * Queue vertex data for the next draw. Optional arrays default to a +Z normal, zero UVs and full ambient light.
     * Input arrays must stay unmodified until the next draw finishes.
     */
    public void updateVertices(float[] positionsXYZ, float[] normalsXYZ, float[] texCoordsUV, float[] vertexOcclusion) {
        checkOpen();
        int vertexCount = positionsXYZ.length / 3;
        if (positionsXYZ.length % 3 != 0
                || (normalsXYZ != null && normalsXYZ.length != positionsXYZ.length)
                || (texCoordsUV != null && texCoordsUV.length != vertexCount * 2)
                || (vertexOcclusion != null && vertexOcclusion.length != vertexCount)) {
            throw new IllegalArgumentException("Attribute arrays do not match the mesh vertex count");
        }
        positions = positionsXYZ;
        normals = normalsXYZ;
        texCoords = texCoordsUV;
        occlusion = vertexOcclusion;
        verticesDirty = true;
    }

    /** Queue new indices independently so animated meshes can reuse fixed GPU topology. */
    public void updateIndices(int[] values) {
        checkOpen();
        int max = -1;
        for (int index : values) {
            if (index < 0) {
                throw new IllegalArgumentException("Mesh indices cannot be negative");
            }
            max = Math.max(max, index);
        }
        indices = values;
        highestIndex = max;
        indicesDirty = true;
    }

    void draw(Mode mode) {
        checkOpen();
        if (indices.length == 0) {
            return;
        }
        if (positions == null || highestIndex >= positions.length / 3
                || indices.length % mode.verticesPerPrimitive != 0) {
            throw new IllegalStateException("Mesh indices do not match the vertices and primitive mode");
        }
        if (vertexArray == 0) {
            createBuffers();
        }
        GlStateManager._glBindVertexArray(vertexArray);
        uploadVertices();
        uploadIndices();
        GL33C.glDrawElements(mode.glMode, indices.length, GL33C.GL_UNSIGNED_INT, 0L);
    }

    private void createBuffers() {
        vertexArray = GL33C.glGenVertexArrays();
        vertexBuffer = GL33C.glGenBuffers();
        indexBuffer = GL33C.glGenBuffers();
        GlStateManager._glBindVertexArray(vertexArray);
        GlStateManager._glBindBuffer(GL33C.GL_ARRAY_BUFFER, vertexBuffer);
        GlStateManager._glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
        attribute(0, 3, 0);
        attribute(1, 3, 3);
        attribute(2, 2, 6);
        attribute(3, 1, 8);
    }

    private static void attribute(int location, int size, int offset) {
        GL33C.glEnableVertexAttribArray(location);
        GL33C.glVertexAttribPointer(location, size, GL33C.GL_FLOAT, false, STRIDE,
                (long) offset * Float.BYTES);
    }

    private void uploadVertices() {
        if (!verticesDirty) {
            return;
        }
        GlStateManager._glBindBuffer(GL33C.GL_ARRAY_BUFFER, vertexBuffer);
        int count = positions.length / 3;
        int required = Math.multiplyExact(count, FLOATS_PER_VERTEX);
        int capacity = stagingVertices == null ? 0 : stagingVertices.capacity();
        if (capacity < required) {
            int grown = Math.max(required, capacity * 2);
            FloatBuffer replacement = MemoryUtil.memAllocFloat(grown);
            MemoryUtil.memFree(stagingVertices);
            stagingVertices = replacement;
            GL33C.glBufferData(GL33C.GL_ARRAY_BUFFER, (long) grown * Float.BYTES, GL33C.GL_DYNAMIC_DRAW);
        }
        stagingVertices.clear();
        for (int i = 0; i < count; i++) {
            int xyz = i * 3;
            int uv = i * 2;
            stagingVertices.put(positions, xyz, 3);
            if (normals == null) {
                stagingVertices.put(0).put(0).put(1);
            } else {
                stagingVertices.put(normals, xyz, 3);
            }
            if (texCoords == null) {
                stagingVertices.put(0).put(0);
            } else {
                stagingVertices.put(texCoords, uv, 2);
            }
            stagingVertices.put(occlusion == null ? 1 : occlusion[i]);
        }
        GL33C.glBufferSubData(GL33C.GL_ARRAY_BUFFER, 0, stagingVertices.flip());
        verticesDirty = false;
    }

    private void uploadIndices() {
        if (!indicesDirty) {
            return;
        }
        int capacity = stagingIndices == null ? 0 : stagingIndices.capacity();
        if (capacity < indices.length) {
            int grown = Math.max(indices.length, capacity * 2);
            IntBuffer replacement = MemoryUtil.memAllocInt(grown);
            MemoryUtil.memFree(stagingIndices);
            stagingIndices = replacement;
            GL33C.glBufferData(GL33C.GL_ELEMENT_ARRAY_BUFFER, (long) grown * Integer.BYTES, GL33C.GL_DYNAMIC_DRAW);
        }
        stagingIndices.clear();
        stagingIndices.put(indices).flip();
        GL33C.glBufferSubData(GL33C.GL_ELEMENT_ARRAY_BUFFER, 0, stagingIndices);
        indicesDirty = false;
    }

    private void checkOpen() {
        RenderSystem.assertOnRenderThread();
        if (closed) {
            throw new IllegalStateException("The mesh is closed");
        }
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (closed) {
            return;
        }
        closed = true;
        if (vertexArray != 0) {
            GL33C.glDeleteVertexArrays(vertexArray);
            GL33C.glDeleteBuffers(vertexBuffer);
            GL33C.glDeleteBuffers(indexBuffer);
        }
        MemoryUtil.memFree(stagingVertices);
        MemoryUtil.memFree(stagingIndices);
        stagingVertices = null;
        stagingIndices = null;
        positions = normals = texCoords = occlusion = null;
        indices = EMPTY_INDICES;
    }
}
