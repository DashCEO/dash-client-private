package com.dash.client.client.mixin;

import com.dash.client.client.DashClientClient;
import com.dash.client.client.TriggerBot;
import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
abstract class RwLocalPlayerMixin {
    // Movement has completed here. Vanilla will publish the resulting pose, then the
    // end-tick callback can verify it. Never send, replace or suppress a movement packet.
    @Inject(method = "sendPosition()V", at = @At("HEAD"))
    private void dash$prepareRw(CallbackInfo ci) {
        TriggerBot.prepareRw(Minecraft.getInstance(), (LocalPlayer) (Object) this);
    }

    // Vanilla tests the angle between the intended and actual step to decide whether
    // a collision is minor. Use the same heading as moveRelative, including at a wall.
    @ModifyExpressionValue(method = "isHorizontalCollisionMinor(Lnet/minecraft/world/phys/Vec3;)Z",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"),
            require = 1, allow = 1)
    private float dash$collisionYaw(float yaw) {
        return DashRotationController.viewYaw((LocalPlayer) (Object) this, yaw);
    }

    // For collinear input and displacement the normalized dot product can round to
    // 1 + one ULP. acos would return NaN and classify a straight step as a hard collision.
    @ModifyArg(method = "isHorizontalCollisionMinor(Lnet/minecraft/world/phys/Vec3;)Z",
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;acos(D)D", remap = false),
            index = 0, require = 1, allow = 1)
    private double dash$collisionCosine(double cosine) {
        if (cosine > 1.0 && cosine <= 1.0 + 4 * Math.ulp(1.0)
                && DashRotationController.manualRwView((LocalPlayer) (Object) this)) return 1.0;
        return cosine;
    }

    @ModifyExpressionValue(method = "updateAutoJump(FF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"),
            require = 2, allow = 2)
    private float dash$autoJumpYaw(float yaw) {
        return DashRotationController.viewYaw((LocalPlayer) (Object) this, yaw);
    }

    @ModifyExpressionValue(method = "updateAutoJump(FF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getForward()Lnet/minecraft/world/phys/Vec3;"),
            require = 1, allow = 1)
    private Vec3 dash$autoJumpForward(Vec3 forward) {
        return DashRotationController.viewForward((LocalPlayer) (Object) this, forward);
    }

    // Vanilla has already checked canStartSprinting here. Do not change WASD, jump, or the stored input.
    @ModifyExpressionValue(method = "aiStep()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Input;sprint()Z"),
            require = 1, allow = 1)
    private boolean dash$rwSprint(boolean manual) {
        return manual || DashClientClient.wantsRwSprint((LocalPlayer) (Object) this);
    }
}
