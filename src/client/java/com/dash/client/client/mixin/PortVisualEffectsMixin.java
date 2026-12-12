package com.dash.client.client.mixin;

import com.dash.client.client.DashVisualEffects;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class PortVisualEffectsMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void dash$beginVisualFrame(GraphicsResourceAllocator allocator, DeltaTracker ticks, boolean outline,
                                      Camera camera, Matrix4f view, Matrix4f projection, Matrix4f cullProjection,
                                      GpuBufferSlice fog, Vector4f background, boolean skyAllowed, CallbackInfo ci) {
        DashVisualEffects.beginFrame(level, camera, view, projection);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void dash$drawVisualFrame(CallbackInfo ci) {
        DashVisualEffects.renderFrame();
    }
}
