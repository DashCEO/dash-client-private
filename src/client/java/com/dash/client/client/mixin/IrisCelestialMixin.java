package com.dash.client.client.mixin;

import com.dash.client.client.Atmosphere;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Iris 1.10 for MC 1.21.11 reads the sky attribute separately for the shadows and the light vectors. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CelestialUniforms", remap = false)
abstract class IrisCelestialMixin {
    @ModifyExpressionValue(method = "getSunAngle(Z)F", require = 0, at = @At(value = "INVOKE",
            target = "Ljava/lang/Float;floatValue()F", ordinal = 0))
    private static float dash$shadowSun(float angle, boolean sun) {
        return Atmosphere.shaderCelestialAngle(angle, sun);
    }

    @ModifyExpressionValue(method = {"getCelestialPosition(ZF)Lorg/joml/Vector4f;",
            "getCelestialPositionInWorldSpace(ZF)Lorg/joml/Vector4f;"}, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/lang/Float;floatValue()F", ordinal = 0))
    private float dash$lightingSun(float angle, boolean sun, float distance) {
        return Atmosphere.shaderCelestialAngle(angle, sun);
    }
}
