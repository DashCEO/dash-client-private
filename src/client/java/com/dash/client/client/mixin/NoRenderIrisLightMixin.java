package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CapturedRenderingState", remap = false)
abstract class NoRenderIrisLightMixin {
    // Filter the pulsing light value at read time, leaving Iris's cached state intact.
    @ModifyReturnValue(method = "getDarknessLightFactor()F", at = @At("RETURN"), require = 0)
    private float dash$darknessLightFactor(float factor) {
        return NoRender.hides(MobEffects.DARKNESS) ? 0.0F : factor;
    }
}
