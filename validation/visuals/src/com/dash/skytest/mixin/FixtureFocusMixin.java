package com.dash.skytest.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The isolated Windows test desktop cannot receive focus from the user's desktop. */
@Mixin(Minecraft.class)
abstract class FixtureFocusMixin {
    @Inject(method = "isWindowActive", at = @At("HEAD"), cancellable = true)
    private void fixtureFocus(CallbackInfoReturnable<Boolean> result) {
        if (Boolean.getBoolean("dash.visuals.keys")) result.setReturnValue(true);
    }
}
