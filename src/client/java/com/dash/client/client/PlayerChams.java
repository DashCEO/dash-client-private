package com.dash.client.client;

import com.dash.client.DashClient;
import com.dash.client.client.render.ShaderPackDefaults;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

/** PlayerChams and the corresponding player-only branch from EntityDispatcherHooks. */
public final class PlayerChams {
    private static final RenderModuleFile CONFIG = new RenderModuleFile("player-chams");
    private static boolean enabled;
    private static MethodHandle shadowPass;
    private static Batch batch;

    private PlayerChams() {}

    static void register() {
        enabled = Boolean.parseBoolean(CONFIG.load().getProperty("enabled"));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> closeBatch());
        if (!ShaderPackDefaults.installed()) return;
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            shadowPass = MethodHandles.publicLookup().findVirtual(api, "isRenderingShadowPass",
                    MethodType.methodType(boolean.class)).bindTo(instance);
        } catch (ReflectiveOperationException | LinkageError e) {
            DashClient.LOGGER.warn("Cannot identify Iris shadow passes for PlayerChams", e);
        }
    }

    static boolean isEnabled() { return enabled; }
    static void toggle() {
        if (CONFIG.save(!enabled)) {
            enabled = !enabled;
            if (!enabled) closeBatch();
        }
    }
    static void disable() { enabled = false; closeBatch(); }

    private static void closeBatch() {
        if (batch != null) {
            batch.close();
            batch = null;
        }
    }

    private static boolean shadowPass() {
        if (!ShaderPackDefaults.active()) return false;
        if (shadowPass == null) return true;
        try {
            return (boolean) shadowPass.invokeExact();
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            DashClient.LOGGER.warn("Cannot determine Iris shadow pass", failure);
            shadowPass = null;
            return true;
        }
    }

    public static boolean applies(EntityRenderState state, SubmitNodeCollector collector) {
        if (!enabled || SaveMode.isPaused() || !(state instanceof AvatarRenderState avatar)
                || !(RenderSystem.getDevice() instanceof GlDevice)) return false;
        var client = Minecraft.getInstance();
        return client.player != null && client.level != null && collector == client.gameRenderer.getSubmitNodeStorage()
                && client.level.getEntity(avatar.id) instanceof Player other
                && other != client.player && other.isAlive() && !shadowPass();
    }

    /** Rendering is deferred in 1.21.11. Isolate this avatar's submissions so the
     * original depth range applies during actual drawing, never to adjacent models. */
    public static void draw(java.util.function.Consumer<SubmitNodeCollector> submit) {
        if (batch == null) batch = new Batch(Minecraft.getInstance());
        batch.draw(submit);
    }

    private static final class Batch implements AutoCloseable {
        private final SubmitNodeStorage nodes = new SubmitNodeStorage();
        private final ByteBufferBuilder arena = new ByteBufferBuilder(65536);
        private final MultiBufferSource.BufferSource buffers = MultiBufferSource.immediate(arena);
        private final FeatureRenderDispatcher dispatcher;

        Batch(Minecraft client) {
            var vanilla = client.renderBuffers();
            dispatcher = new FeatureRenderDispatcher(nodes, client.getBlockRenderer(), buffers,
                    client.getAtlasManager(), vanilla.outlineBufferSource(), vanilla.crumblingBufferSource(), client.font);
        }

        void draw(java.util.function.Consumer<SubmitNodeCollector> submit) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var previous = stack.mallocDouble(2);
                GL33C.glGetDoublev(GL33C.GL_DEPTH_RANGE, previous);
                try {
                    GL33C.glDepthRange(0, .01);
                    submit.accept(nodes);
                    dispatcher.renderAllFeatures();
                } finally {
                    try {
                        buffers.endBatch();
                    } finally {
                        GL33C.glDepthRange(previous.get(0), previous.get(1));
                        nodes.clear();
                        nodes.endFrame();
                        dispatcher.endFrame();
                    }
                }
            }
        }

        public void close() {
            dispatcher.close();
            arena.close();
        }
    }
}
