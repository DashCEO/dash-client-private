package com.dash.client.client.mixin;

import com.dash.client.client.Velocity;
import com.dash.client.client.DashVisualEffects;
import com.dash.client.client.render.PackWorldOverlays;
import com.dash.client.client.render.sky.DashSkyRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
    // This point follows all LevelRenderer RETURN injections (including Iris' final composite)
    // and precedes the vanilla hand depth clear, screen effects, HUD and Glintwein UI.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"))
    private void dash$finishWorld(CallbackInfo ci) {
        DashSkyRenderer.finishShaderSky();
        DashVisualEffects.renderFrame();
        PackWorldOverlays.finish();
    }

    @Redirect(method = "bobHurt", at = @At(value = "INVOKE",
            target = "Ljava/lang/Double;doubleValue()D", remap = false))
    private double dashDamageTilt(Double vanillaTilt) {
        Minecraft client = Minecraft.getInstance();
        return Velocity.isActive() && client.player != null && client.getCameraEntity() == client.player
                ? 0.0 : vanillaTilt.doubleValue();
    }
}
