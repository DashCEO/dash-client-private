package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Iris reads the camera's effects independently of vanilla fog and sky rendering.
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
abstract class NoRenderIrisUniformsMixin {
    @ModifyReturnValue(method = "getDarknessFactor()F", at = @At("RETURN"), require = 0)
    private static float dash$darknessFactor(float factor) {
        return NoRender.hides(MobEffects.DARKNESS) ? 0.0F : factor;
    }

    @ModifyReturnValue(method = "getBlindness()F", at = @At("RETURN"), require = 0)
    private static float dash$blindness(float factor) {
        return NoRender.hides(MobEffects.BLINDNESS) ? 0.0F : factor;
    }
}
