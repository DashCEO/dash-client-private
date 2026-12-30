package com.dash.client.client.mixin;

import com.dash.client.client.MirrorSession;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class MirrorGameMixin {
    // This call runs only on a world pass, after the hand and before HUD, chat, overlays and screens.
    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;)V"))
    private void dash$captureWorldView(CallbackInfo ci) {
        MirrorSession.capture();
    }
}
