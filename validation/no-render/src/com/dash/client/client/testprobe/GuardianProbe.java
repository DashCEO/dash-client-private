package com.dash.client.client.testprobe;

import com.dash.client.client.NoRenderSmoke;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.particle.ElderGuardianParticleGroup$State")
abstract class GuardianProbe {
    // The loop body only executes when the apparition is actually submitted.
    @Inject(method = "submit", at = @At(value = "INVOKE", target = "Ljava/util/Iterator;next()Ljava/lang/Object;", remap = false))
    private void recordApparition(CallbackInfo ci) {
        NoRenderSmoke.draw("guardian");
    }
}
