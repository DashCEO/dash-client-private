package com.dash.client.client.mixin;

import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Feed the visible angles into vanilla's hand bob history on each tick. */
@Mixin(LocalPlayer.class)
abstract class RwHandBobMixin {
    @ModifyExpressionValue(method = "applyInput()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"),
            require = 1, allow = 1)
    private float dash$rwBobYaw(float original) {
        return DashRotationController.viewYaw((LocalPlayer) (Object) this, original);
    }

    @ModifyExpressionValue(method = "applyInput()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getXRot()F"),
            require = 1, allow = 1)
    private float dash$rwBobPitch(float original) {
        return DashRotationController.viewPitch((LocalPlayer) (Object) this, original);
    }
}
