package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import net.minecraft.client.Minecraft;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.particle.ElderGuardianParticleGroup$State")
abstract class NoRenderGuardianMixin {
    // The curse apparition is a separate visual event. Keep its sound and unrelated particles.
    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void dash$fatigueApparition(CallbackInfo ci) {
        if (!NoRender.hides(MobEffects.MINING_FATIGUE)) return;
        var player = Minecraft.getInstance().player;
        if (player != null && player.hasEffect(MobEffects.MINING_FATIGUE)) ci.cancel();
    }
}
