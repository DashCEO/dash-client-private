package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntity.class)
abstract class NoRenderParticleMixin {
    // At the final visual call only, after the vanilla random selection and tick logic.
    @WrapWithCondition(method = "tickEffects", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private boolean dash$localPotionParticle(Level level, ParticleOptions options, double x, double y, double z,
                                              double vx, double vy, double vz) {
        if (!((Object) this instanceof LocalPlayer player) || player != Minecraft.getInstance().player
                || !(options instanceof ColorParticleOption color)) return true;
        return !NoRender.hidesParticle(color, player.getActiveEffects());
    }
}
