package com.dash.client.client.mixin;

import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemInHandRenderer.class)
abstract class RwHandRendererMixin {
    @ModifyExpressionValue(method = "renderHandsWithItems",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getViewYRot(F)F"),
            require = 1, allow = 1)
    private float dash$rwHandYaw(float original, @Local(argsOnly = true) LocalPlayer player) {
        return DashRotationController.viewYaw(player, original);
    }

    // The hand pose and the relative bob transform sample pitch independently.
    @ModifyExpressionValue(method = "renderHandsWithItems", at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getXRot(F)F"),
            @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getViewXRot(F)F")
    }, require = 2, allow = 2)
    private float dash$rwHandPitch(float original, @Local(argsOnly = true) LocalPlayer player) {
        return DashRotationController.viewPitch(player, original);
    }
}
