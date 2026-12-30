package com.dash.client.client.mixin;

import com.dash.client.client.FreeCam;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
abstract class FreeCamPlayerMixin {
    // Match the donor's swap back to the real player for movement and world simulation.
    // Vanilla computes and reports the actual player position, even when the camera is detached.
    @ModifyReturnValue(method = "isControlledCamera", at = @At("RETURN"))
    private boolean dash$realPlayerControl(boolean vanilla) {
        return vanilla || FreeCam.controlsPlayer((LocalPlayer) (Object) this);
    }
}
