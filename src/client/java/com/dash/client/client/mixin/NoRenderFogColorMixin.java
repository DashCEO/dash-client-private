package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(FogRenderer.class)
abstract class NoRenderFogColorMixin {
    // Darkness separately suppresses night vision after fog selection. Keep
    // the night vision test itself and the water/void adjustments intact.
    @ModifyExpressionValue(method = "computeFogColor",
            slice = @Slice(from = @At(value = "FIELD",
                    target = "Lnet/minecraft/world/effect/MobEffects;DARKNESS:Lnet/minecraft/core/Holder;")),
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z"))
    private boolean dash$darknessBlocksNightVision(boolean present) {
        return present && !NoRender.hides(MobEffects.DARKNESS);
    }
}
