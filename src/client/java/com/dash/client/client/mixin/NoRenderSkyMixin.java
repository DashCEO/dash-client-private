package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(LevelRenderer.class)
abstract class NoRenderSkyMixin {
    // Filter the two operands independently so one visible effect still blocks the sky.
    @ModifyExpressionValue(method = "doesMobEffectBlockSky",
            slice = @Slice(from = @At(value = "FIELD",
                    target = "Lnet/minecraft/world/effect/MobEffects;BLINDNESS:Lnet/minecraft/core/Holder;")),
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z"))
    private boolean dash$blindnessBlocksSky(boolean present) {
        return present && !NoRender.hides(MobEffects.BLINDNESS);
    }

    @ModifyExpressionValue(method = "doesMobEffectBlockSky",
            slice = @Slice(from = @At(value = "FIELD",
                    target = "Lnet/minecraft/world/effect/MobEffects;DARKNESS:Lnet/minecraft/core/Holder;")),
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z"))
    private boolean dash$darknessBlocksSky(boolean present) {
        return present && !NoRender.hides(MobEffects.DARKNESS);
    }
}
