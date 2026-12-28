package com.dash.client.client.mixin;

import com.dash.client.client.StableCamera;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntity.class)
abstract class NoRenderNauseaMixin {
    // Vanilla's vignette and projection and Iris's separate model-view transform
    // share this visual blend. Leave portal intensity and the effect instance intact.
    @ModifyReturnValue(method = "getEffectBlendFactor", at = @At("RETURN"))
    private float dash$nauseaBlend(float blend, Holder<MobEffect> effect, float partialTick) {
        return (Object) this instanceof LocalPlayer player
                && StableCamera.suppressEffectBlend(Minecraft.getInstance(), player, effect) ? 0.0F : blend;
    }
}
