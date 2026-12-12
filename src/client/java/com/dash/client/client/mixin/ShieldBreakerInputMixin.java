package com.dash.client.client.mixin;

import com.dash.client.client.ShieldBreaker;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class ShieldBreakerInputMixin {
    @Inject(method = "startAttack", at = @At("HEAD"))
    private void dash$selectShieldAxe(CallbackInfoReturnable<Boolean> callback) {
        ShieldBreaker.onAttackInput((Minecraft) (Object) this);
    }
}