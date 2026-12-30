package com.dash.client.client.mixin;

import com.dash.client.client.AuctionHelper;
import com.dash.client.client.ItemTracker;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read-only notifications after vanilla processes the packet on the client thread. */
@Mixin(ClientPacketListener.class)
abstract class ItemTrackerPacketMixin {
    @Inject(method = "handleAnimate", at = @At("TAIL"))
    private void dashItems$swing(ClientboundAnimatePacket packet, CallbackInfo ci) {
        ItemTracker.observe(packet);
    }

    @Inject(method = "handleEntityEvent", at = @At("TAIL"))
    private void dashItems$totem(ClientboundEntityEventPacket packet, CallbackInfo ci) {
        ItemTracker.observe(packet);
    }

    @Inject(method = "handleSoundEvent", at = @At("TAIL"))
    private void dashItems$sound(ClientboundSoundPacket packet, CallbackInfo ci) {
        ItemTracker.observe(packet);
    }

    @Inject(method = "handleUpdateMobEffect", at = @At("TAIL"))
    private void dashItems$effect(ClientboundUpdateMobEffectPacket packet, CallbackInfo ci) {
        ItemTracker.observe(packet);
    }

    @Inject(method = "handleRemoveMobEffect", at = @At("TAIL"))
    private void dashItems$clearEffect(ClientboundRemoveMobEffectPacket packet, CallbackInfo ci) {
        ItemTracker.observe(packet);
    }

    @Inject(method = "handleContainerSetSlot", at = @At("TAIL"))
    private void dashItems$slot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        AuctionHelper.slotsChanged(packet.getContainerId());
    }

    @Inject(method = "handleContainerContent", at = @At("TAIL"))
    private void dashItems$contents(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        AuctionHelper.slotsChanged(packet.containerId());
    }
}
