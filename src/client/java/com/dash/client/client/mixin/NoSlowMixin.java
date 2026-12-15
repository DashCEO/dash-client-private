package com.dash.client.client.mixin;

import com.dash.client.client.NoSlow;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
abstract class NoSlowMixin {
    @ModifyExpressionValue(method = "modifyInput(Lnet/minecraft/world/phys/Vec2;)Lnet/minecraft/world/phys/Vec2;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;itemUseSpeedMultiplier()F"),
            require = 1, allow = 1)
    private float dash$itemUseFactor(float original) {
        return NoSlow.itemUseFactor((LocalPlayer) (Object) this, original);
    }
}
