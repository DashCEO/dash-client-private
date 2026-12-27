package com.dash.client.client.mixin;

import com.dash.client.client.DashClientClient;
import com.dash.client.client.ManualHitFeedback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundCooldownPacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Inject(method = "handleItemCooldown", at = @At("TAIL"))
    private void dashObserveHelperCooldown(ClientboundCooldownPacket packet, CallbackInfo ci) {
        com.dash.client.client.helper.FTHelper.onServerCooldown(packet.cooldownGroup(), packet.duration());
    }


    @Inject(method = "handleDamageEvent", at = @At("TAIL"))
    private void dashOnDamage(ClientboundDamageEventPacket packet, CallbackInfo ci) {
        ManualHitFeedback.onDamage(Minecraft.getInstance(), packet);
        DashClientClient.onDamageEvent(packet);
    }

    @Inject(method = "handleAnimate", at = @At("TAIL"))
    private void dashObserveCritSignal(ClientboundAnimatePacket packet, CallbackInfo ci) {
        ManualHitFeedback.onAnimate(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleSetEntityData", at = @At("TAIL"))
    private void dashObserveHealth(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
        ManualHitFeedback.onEntityData(Minecraft.getInstance(), packet);
    }

}
