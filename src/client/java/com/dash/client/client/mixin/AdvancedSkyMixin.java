package com.dash.client.client.mixin;

import com.dash.client.client.render.sky.DashSkyRenderer;
import com.dash.client.client.render.PackWorldOverlays;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.LevelRenderState;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class AdvancedSkyMixin {
    @Shadow private ClientLevel level;
    @Shadow @Final private LevelRenderState levelRenderState;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void dash$beginSkyFrame(GraphicsResourceAllocator allocator, DeltaTracker ticks, boolean outline,
                                    Camera camera, Matrix4f view, Matrix4f projection, Matrix4f cullProjection,
                                    GpuBufferSlice fog, Vector4f background, boolean skyAllowed, CallbackInfo ci) {
        DashSkyRenderer.beginFrame(level, camera, view, projection, ticks.getGameTimeDeltaPartialTick(false), skyAllowed);
        PackWorldOverlays.begin(camera, view);
    }

    @WrapOperation(method = "addSkyPass", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
    private void dash$drawCustomSky(FramePass pass, Runnable vanilla, Operation<Void> original,
                                    @Local(argsOnly = true) GpuBufferSlice fog) {
        if (!DashSkyRenderer.prepared()) {
            original.call(pass, vanilla);
            return;
        }
        original.call(pass, (Runnable) () -> {
            if (DashSkyRenderer.requiresVanillaBase()) {
                vanilla.run();
                DashSkyRenderer.render(levelRenderState.skyRenderState);
            } else {
                RenderSystem.setShaderFog(fog);
                if (!DashSkyRenderer.render(levelRenderState.skyRenderState)) {
                    vanilla.run();
                }
            }
            DashSkyRenderer.drawSkyPattern();
        });
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void dash$resetSkyOnWorldChange(ClientLevel newLevel, CallbackInfo ci) {
        DashSkyRenderer.resetWorld();
    }
}
