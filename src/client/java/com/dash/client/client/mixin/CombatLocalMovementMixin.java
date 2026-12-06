package com.dash.client.client.mixin;

import com.dash.client.client.DashClientClient;
import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
abstract class CombatLocalMovementMixin {
    @ModifyExpressionValue(method = {"updateAutoJump", "isHorizontalCollisionMinor"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"))
    private float dash$collisionAndAutoJumpHeading(float yaw) {
        return DashRotationController.movementYaw((LocalPlayer) (Object) this, yaw);
    }

    @ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Input;sprint()Z"))
    private boolean dash$autoSprintRequest(boolean manualSprint) {
        return DashClientClient.requestAutoSprint((LocalPlayer) (Object) this, manualSprint);
    }
}
