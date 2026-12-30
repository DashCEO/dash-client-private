package com.dash.client.client.mixin;

import com.dash.client.client.ElytraSwap;
import com.dash.client.client.FreeCam;
import com.dash.client.client.Velocity;
import com.dash.client.client.MirrorSession;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(KeyboardInput.class)
abstract class ActionInputMixin {
    // Adapt the event once, before vanilla calculates its normalized movement vector.
    // Raw key mappings stay intact so there are no synthetic releases to undo.
    @ModifyExpressionValue(method = "tick", at = @At(value = "NEW",
            target = "net/minecraft/world/entity/player/Input"), require = 1, allow = 1)
    private Input dash$moduleInput(Input vanilla) {
        if (FreeCam.isActive() || ElytraSwap.blocksMovement()) return Input.EMPTY;
        return Velocity.onInput(MirrorSession.movement(vanilla));
    }
}
