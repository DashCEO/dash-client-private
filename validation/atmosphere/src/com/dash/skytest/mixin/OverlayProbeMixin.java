package com.dash.skytest.mixin;

import com.dash.client.client.OverlaySmoke;
import com.dash.client.client.render.PackWorldOverlays;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PackWorldOverlays.class, remap = false)
abstract class OverlayProbeMixin {
    @Inject(method = "finish", at = @At("HEAD"))
    private static void before(CallbackInfo ci) { OverlaySmoke.sample(false); }

    @Inject(method = "finish", at = @At("RETURN"))
    private static void after(CallbackInfo ci) { OverlaySmoke.sample(true); }
}
