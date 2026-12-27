package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.WorldTimeUniforms", remap = false)
abstract class IrisDaylightMixin {
    @ModifyReturnValue(method = "getWorldDayTime()I", at = @At("RETURN"), require = 0)
    private static int dash$visualTime(int time) {
        return Atmosphere.shaderDayTime(time);
    }
}
