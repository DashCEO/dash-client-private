package com.dash.client.client.mixin;

import com.dash.client.client.GothSkin;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractClientPlayer.class)
abstract class GothSkinMixin {
    @Inject(method = "getSkin", at = @At("RETURN"), cancellable = true)
    private void dash$applyGothSkin(CallbackInfoReturnable<PlayerSkin> result) {
        PlayerSkin skin = result.getReturnValue();
        PlayerSkin replacement = GothSkin.apply((AbstractClientPlayer) (Object) this, skin);
        if (replacement != skin) {
            result.setReturnValue(replacement);
        }
    }
}
