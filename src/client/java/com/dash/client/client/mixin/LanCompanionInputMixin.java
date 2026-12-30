package com.dash.client.client.mixin;

import com.dash.client.client.LanCompanion;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class LanCompanionInputMixin {
    @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/KeyMapping;isDown()Z"))
    private boolean companion$held(KeyMapping key, Operation<Boolean> original) {
        return original.call(key) || LanCompanion.down(key);
    }

    @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/KeyMapping;consumeClick()Z"))
    private boolean companion$click(KeyMapping key, Operation<Boolean> original) {
        boolean local = original.call(key);
        boolean remote = LanCompanion.click(key);
        return local || remote;
    }
}

@Mixin(KeyboardInput.class)
abstract class LanCompanionMovementMixin {
    @ModifyExpressionValue(method = "tick", at = @At(value = "NEW", target = "net/minecraft/world/entity/player/Input"),
            require = 1, allow = 1)
    private Input companion$movement(Input input) {
        return LanCompanion.movement(input);
    }
}

@Mixin(KeyboardHandler.class)
abstract class LanCompanionKeyboardMixin {
    @Inject(method = "keyPress", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lcom/mojang/blaze3d/platform/FramerateLimitTracker;onInputReceived()V"), cancellable = true)
    private void companion$handoff(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (LanCompanion.hostKey(Minecraft.getInstance(), event.key(), action)) ci.cancel();
    }
}

@Mixin(MouseHandler.class)
abstract class LanCompanionMouseMixin {
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "turnPlayer(D)V", at = @At("HEAD"))
    private void companion$localMovement(double dt, CallbackInfo ci) {
        if (accumulatedDX != 0 || accumulatedDY != 0) LanCompanion.localMouseMoved();
    }
}
