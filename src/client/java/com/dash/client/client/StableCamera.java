package com.dash.client.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

/** Visual-only camera policy. Never changes the player, effects or saved video options. */
public final class StableCamera {
    private StableCamera() {}

    public static boolean isLocalView(Minecraft client) {
        return !SaveMode.isPaused() && client.player != null && client.level != null
                && client.getCameraEntity() == client.player;
    }

    /** The world projection follows the current video setting; deliberate Zoom is applied afterwards. */
    public static float baseFov(Minecraft client, boolean useFovSetting, float vanillaFov) {
        return useFovSetting && isLocalView(client) && !client.gameRenderer.isPanoramicMode()
                ? client.options.fov().get().floatValue() : vanillaFov;
    }

    public static boolean suppressHurtTransform(Minecraft client) {
        return isLocalView(client);
    }

    /** Keep the normal walking animation unless harmful effects require a steady view. */
    public static boolean suppressViewBobbing(Minecraft client) {
        if (!isLocalView(client)) return false;
        for (MobEffectInstance effect : client.player.getActiveEffects()) {
            if (effect.getEffect().value().getCategory() == MobEffectCategory.HARMFUL) return true;
        }
        return false;
    }

    /** Suppress only the nausea contribution to the rendered distortion, not its gameplay state. */
    public static boolean suppressEffectBlend(Minecraft client, LocalPlayer player, Holder<MobEffect> effect) {
        return player == client.player && effect.equals(MobEffects.NAUSEA) && NoRender.hides(effect);
    }
}
