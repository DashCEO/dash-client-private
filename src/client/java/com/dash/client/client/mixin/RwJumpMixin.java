package com.dash.client.client.mixin;

import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntity.class)
abstract class RwJumpMixin {
    // The horizontal sprint-jump impulse has a separate heading read.
    @ModifyExpressionValue(method = "jumpFromGround()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getYRot()F"),
            require = 1, allow = 1)
    private float dash$rwSprintJumpHeading(float original) {
        return (Object) this instanceof LocalPlayer player
                ? DashRotationController.viewYaw(player, original) : original;
    }
}
