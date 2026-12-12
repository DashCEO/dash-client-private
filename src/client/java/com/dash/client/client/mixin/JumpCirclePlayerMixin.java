package com.dash.client.client.mixin;

import com.dash.client.client.JumpCircles;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class JumpCirclePlayerMixin {
    @Inject(method = "jumpFromGround", at = @At("TAIL"))
    private void dash$recordJumpCircle(CallbackInfo ci) {
        JumpCircles.jumped((LivingEntity) (Object) this);
    }
}
