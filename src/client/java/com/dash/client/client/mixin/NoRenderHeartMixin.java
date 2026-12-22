package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(targets = "net.minecraft.client.gui.Gui$HeartType")
abstract class NoRenderHeartMixin {
    // Leave poison, freezing, absorption and the actual health calculation to Minecraft.
    @ModifyExpressionValue(method = "forPlayer", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/effect/MobEffects;WITHER:Lnet/minecraft/core/Holder;")),
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/world/entity/player/Player;hasEffect(Lnet/minecraft/core/Holder;)Z"))
    private static boolean dash$witherHearts(boolean active) {
        return active && !NoRender.hides(MobEffects.WITHER);
    }
}
