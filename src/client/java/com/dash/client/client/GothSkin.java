package com.dash.client.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

public final class GothSkin {
    private static final ClientAsset.Texture WIDE = new ClientAsset.ResourceTexture(
            Identifier.fromNamespaceAndPath("dash-client", "entity/goth_skin"));
    private static final ClientAsset.Texture SLIM = new ClientAsset.ResourceTexture(
            Identifier.fromNamespaceAndPath("dash-client", "entity/goth_skin_slim"));
    private static PlayerSkin originalSkin;
    private static PlayerSkin cosmeticSkin;

    private GothSkin() {
    }

    static boolean isEnabled() {
        return CosmeticsSettings.gothSkin();
    }

    static void toggle() {
        CosmeticsSettings.toggleGothSkin();
        originalSkin = null;
        cosmeticSkin = null;
    }

    public static PlayerSkin apply(AbstractClientPlayer player, PlayerSkin original) {
        if (!isEnabled() || SaveMode.isPaused() || player != Minecraft.getInstance().player || original == null) {
            return original;
        }
        if (!original.equals(originalSkin)) {
            ClientAsset.Texture texture = original.model() == PlayerModelType.SLIM ? SLIM : WIDE;
            cosmeticSkin = new PlayerSkin(texture, original.cape(), original.elytra(), original.model(), original.secure());
            originalSkin = original;
        }
        return cosmeticSkin;
    }
}
