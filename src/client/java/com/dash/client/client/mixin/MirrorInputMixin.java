package com.dash.client.client.mixin;

import com.dash.client.client.MirrorSession;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Minecraft.class)
abstract class MirrorInputMixin {
    @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;isDown()Z"))
    private boolean dash$mirrorHeld(KeyMapping key, Operation<Boolean> original) {
        return original.call(key) || MirrorSession.down(key);
    }

    @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;consumeClick()Z"))
    private boolean dash$mirrorClick(KeyMapping key, Operation<Boolean> original) {
        boolean local = original.call(key);
        // Consume both sources on a simultaneous click so vanilla's while loop won't replay it.
        boolean remote = MirrorSession.click(key);
        return local || remote;
    }
}
