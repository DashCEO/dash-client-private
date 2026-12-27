package com.dash.skytest.mixin;

import com.dash.client.client.PackProbe;
import com.dash.client.client.render.sky.DashSkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = DashSkyRenderer.class, remap = false)
abstract class SkyPassProbeMixin {
    @Inject(method = "finishShaderSky", at = @At("HEAD"))
    private static void beforeGrade(CallbackInfo ci) { PackProbe.sample(false); }

    @Inject(method = "finishShaderSky", at = @At("RETURN"))
    private static void afterGrade(CallbackInfo ci) { PackProbe.sample(true); }
}
