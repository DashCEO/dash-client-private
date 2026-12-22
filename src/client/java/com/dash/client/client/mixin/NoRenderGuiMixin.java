package com.dash.client.client.mixin;

import com.dash.client.client.NoRender;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.Collection;
import net.minecraft.client.gui.Gui;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Gui.class)
abstract class NoRenderGuiMixin {
    @ModifyExpressionValue(method = "renderEffects", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dash$visibleHudEffects(Collection<MobEffectInstance> effects) {
        return NoRender.visibleEffects(effects);
    }

    // At reduced distortion strength vanilla draws a green vignette instead of the full wobble.
    @ModifyExpressionValue(method = "renderCameraOverlays", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getEffectBlendFactor(Lnet/minecraft/core/Holder;F)F"))
    private float dash$nauseaOverlay(float blend) {
        return NoRender.hides(MobEffects.NAUSEA) ? 0.0F : blend;
    }
}
