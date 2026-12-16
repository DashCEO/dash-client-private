package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.AtmosphericFogEnvironment;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AtmosphericFogEnvironment.class)
abstract class CosmicFogMixin {
    @Inject(method = "setupFog", at = @At("RETURN"))
    private void dash$haze(FogData data, Camera camera, ClientLevel level, float distance,
                           DeltaTracker ticks, CallbackInfo ci) {
        if (camera.getFluidInCamera() == FogType.NONE) Atmosphere.applyHaze(level, data, distance);
    }

    @Inject(method = "getBaseColor", at = @At("RETURN"), cancellable = true)
    private void dash$cosmicHorizon(ClientLevel level, Camera camera, int renderDistance,
                                   float partialTick, CallbackInfoReturnable<Integer> cir) {
        int original = cir.getReturnValueI();
        int color = Atmosphere.fogColor(level, original);
        if (color != original) cir.setReturnValue(color);
    }
}
