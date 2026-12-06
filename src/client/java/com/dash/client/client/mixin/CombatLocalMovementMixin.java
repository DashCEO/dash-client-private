package com.dash.client.client.mixin;

import com.dash.client.client.DashClientClient;
import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
abstract class CombatLocalMovementMixin {
    @Inject(method = "aiStep", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/player/ClientInput;tick()V"))
    private void dash$releaseRotationForMovement(CallbackInfo ci) {
        DashRotationController.releaseForMovement(Minecraft.getInstance(), (LocalPlayer) (Object) this);
    }

    @ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Input;sprint()Z"))
    private boolean dash$autoSprintRequest(boolean manualSprint) {
        return DashClientClient.requestAutoSprint((LocalPlayer) (Object) this, manualSprint);
    }
}
