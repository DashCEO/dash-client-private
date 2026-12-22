package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LightTexture.class)
abstract class NoRenderLightTextureMixin {
    @Unique private boolean dash$hideDarkness;

    // Rebuild a cached lightmap once when the toggle changes, even between game ticks.
    @ModifyExpressionValue(method = "updateLightTexture", at = @At(value = "FIELD", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/LightTexture;updateLightTexture:Z"))
    private boolean dash$refreshDarkness(boolean dirty) {
        boolean hide = NoRender.hides(MobEffects.DARKNESS);
        boolean changed = hide != dash$hideDarkness;
        dash$hideDarkness = hide;
        return dirty || changed;
    }

    // This one blend drives both the pulsing darkness and the gamma reduction.
    @ModifyExpressionValue(method = "updateLightTexture", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getEffectBlendFactor(Lnet/minecraft/core/Holder;F)F"))
    private float dash$darknessLightmapBlend(float blend) {
        return dash$hideDarkness ? 0.0F : blend;
    }
}
