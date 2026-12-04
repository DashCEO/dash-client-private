package com.dash.client.client.mixin;

import com.dash.client.client.StableCamera;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class StableCameraMixin {
    @Inject(method = "bobHurt(Lcom/mojang/blaze3d/vertex/PoseStack;F)V", at = @At("HEAD"), cancellable = true)
    private void dash$stableHurtCamera(PoseStack pose, float partialTick, CallbackInfo ci) {
        if (StableCamera.suppressHurtTransform(Minecraft.getInstance())) ci.cancel();
    }

    @Inject(method = "bobView(Lcom/mojang/blaze3d/vertex/PoseStack;F)V", at = @At("HEAD"), cancellable = true)
    private void dash$stableEffectBobbing(PoseStack pose, float partialTick, CallbackInfo ci) {
        if (StableCamera.suppressViewBobbing(Minecraft.getInstance())) ci.cancel();
    }

    @WrapOperation(method = {"tick()V", "renderLevel(Lnet/minecraft/client/DeltaTracker;)V"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getEffectBlendFactor(Lnet/minecraft/core/Holder;F)F"))
    private float dash$stableNauseaCamera(LocalPlayer player, Holder<MobEffect> effect, float partialTick,
                                          Operation<Float> original) {
        return StableCamera.suppressEffectBlend(Minecraft.getInstance(), player, effect)
                ? 0.0F : original.call(player, effect, partialTick);
    }
}
