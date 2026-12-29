package com.dash.client.client.mixin;

import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Entity.class)
abstract class RwMovementMixin {
    // Keep vanilla's input normalization and acceleration relative to the mouse view.
    @ModifyExpressionValue(method = "moveRelative(FLnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getYRot()F"),
            require = 1, allow = 1)
    private float dash$rwMovementHeading(float original) {
        return (Object) this instanceof LocalPlayer player
                ? DashRotationController.viewYaw(player, original) : original;
    }
}
