package com.dash.client.client.mixin;

import com.dash.client.client.WardenModule;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Attenuate only Warden-owned forward input, once, after vanilla item and sneak handling. */
@Mixin(LocalPlayer.class)
abstract class WardenMovementMixin {
    @ModifyExpressionValue(method = "applyInput()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;modifyInput(Lnet/minecraft/world/phys/Vec2;)Lnet/minecraft/world/phys/Vec2;"),
            require = 1, allow = 1)
    private Vec2 dash$wardenWalk(Vec2 original) {
        if (original.y <= 0 || original.x != 0) return original;
        float scale = WardenModule.inputScale((LocalPlayer) (Object) this);
        return scale < 1 ? original.scale(scale) : original;
    }
}
