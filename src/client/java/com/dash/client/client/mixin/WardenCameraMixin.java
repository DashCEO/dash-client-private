package com.dash.client.client.mixin;

import com.dash.client.client.WardenModule;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The local player's view angles otherwise jump to each new tick before the first rendered frame. */
@Mixin(Camera.class)
abstract class WardenCameraMixin {
    @ModifyExpressionValue(method = "setup(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;ZZF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewYRot(F)F"))
    private float dash$wardenYaw(float yaw, Level level, Entity entity, boolean detached, boolean mirror, float partialTick) {
        return yaw - WardenModule.cameraOffset(entity, partialTick, true);
    }

    @ModifyExpressionValue(method = "setup(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;ZZF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewXRot(F)F"))
    private float dash$wardenPitch(float pitch, Level level, Entity entity, boolean detached, boolean mirror, float partialTick) {
        return pitch - WardenModule.cameraOffset(entity, partialTick, false);
    }
}
