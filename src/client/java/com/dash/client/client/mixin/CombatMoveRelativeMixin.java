package com.dash.client.client.mixin;

import com.dash.client.client.core.DashRotationController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Entity.class)
abstract class CombatMoveRelativeMixin {
    @ModifyExpressionValue(method = "moveRelative", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;getYRot()F"))
    private float dash$movementHeading(float yaw) {
        return DashRotationController.movementYaw((Entity) (Object) this, yaw);
    }
}
