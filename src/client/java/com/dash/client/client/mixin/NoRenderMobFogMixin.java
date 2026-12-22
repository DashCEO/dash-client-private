package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.fog.environment.MobEffectFogEnvironment;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MobEffectFogEnvironment.class)
abstract class NoRenderMobFogMixin {
    @Shadow public abstract Holder<MobEffect> getMobEffect();

    // The same predicate selects fog distance and fog color. Let Minecraft choose
    // the next applicable environment, including the other effect if still visible.
    @ModifyExpressionValue(method = "isApplicable", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z"))
    private boolean dash$visibleMobFog(boolean present) {
        return present && !NoRender.hides(getMobEffect());
    }
}
