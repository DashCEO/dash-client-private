package com.dash.client.client.render;

import com.dash.client.client.render.sky.DashSkyRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.gizmos.GizmoCollector;
import net.minecraft.gizmos.Gizmos;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import java.util.function.Consumer;

/** Only Dash's frame-local geometry goes here. Iris 1.10.8 does not map the
 * vanilla gizmo fan, point and filled-box programs in its world passes. */
public final class PackWorldOverlays {
    private static final Matrix4f VIEW = new Matrix4f();
    private static final CameraRenderState CAMERA = new CameraRenderState();
    private static final PoseStack POSES = new PoseStack();
    private static DrawableGizmoPrimitives shapes;
    private static Consumer<MultiBufferSource> pending;
    private static ByteBufferBuilder arena;
    private static MultiBufferSource.BufferSource buffers;
    private static final GizmoCollector COLLECTOR = gizmo -> {
        if (shapes == null) shapes = new DrawableGizmoPrimitives();
        gizmo.emit(shapes, 1.0F);
        return GizmoCollector.IGNORED;
    };

    private PackWorldOverlays() {}

    public static void begin(Camera camera, Matrix4fc view) {
        shapes = null;
        pending = null;
        CAMERA.initialized = camera != null && camera.isInitialized() && DashSkyRenderer.shaderPackActive();
        if (CAMERA.initialized) {
            VIEW.set(view);
            CAMERA.pos = camera.position();
            CAMERA.orientation = camera.rotation();
        }
    }

    public static Gizmos.TemporaryCollection collect(Minecraft client) {
        return CAMERA.initialized ? Gizmos.withCollector(COLLECTOR) : client.levelRenderer.collectPerFrameGizmos();
    }

    /** One draw per frame. The registered method is stateless: no Fabric context, entity
     * or world buffer is retained across the shader pack's intermediate passes. */
    public static void indicators(MultiBufferSource world, Consumer<MultiBufferSource> draw) {
        if (CAMERA.initialized) pending = draw;
        else if (world != null) draw.accept(world);
    }

    /** After Iris' final pass, while Minecraft still has the world depth attachment. */
    public static void finish() {
        var batch = shapes;
        shapes = null;
        var draw = pending;
        pending = null;
        boolean hasShapes = batch != null && !batch.isEmpty();
        if (!CAMERA.initialized || (!hasShapes && draw == null)) return;
        if (arena == null) {
            arena = new ByteBufferBuilder(128 * 1024);
            buffers = MultiBufferSource.immediate(arena);
        }
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try {
            modelView.mul(VIEW);
            if (draw != null) draw.accept(buffers);
            if (hasShapes) batch.render(POSES, buffers, CAMERA, VIEW);
            buffers.endBatch();
        } finally {
            modelView.popMatrix();
        }
    }

    public static void close() {
        shapes = null;
        pending = null;
        CAMERA.initialized = false;
        buffers = null;
        if (arena != null) arena.close();
        arena = null;
    }
}
