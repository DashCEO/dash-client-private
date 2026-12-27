package com.dash.client.client.mixin;

import com.dash.client.client.WardenContainerOps;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import com.dash.client.client.WardenModule;
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes server-applied state only; never cancels or changes vanilla packet handling. */
@Mixin(ClientPacketListener.class)
public abstract class WardenSyncMixin {
    @Inject(method = "handleMovePlayer", at = @At("TAIL"))
    private void dashWardenCorrection(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        WardenModule.onPositionCorrection();
    }

    @Inject(method = "handleAwardStats", at = @At("TAIL"))
    private void dashWardenSynced(ClientboundAwardStatsPacket packet, CallbackInfo ci) {
        WardenContainerOps.onStatsReceived(Minecraft.getInstance());
    }

    @Inject(method = "handleOpenScreen", at = @At("TAIL"))
    private void dashWardenOpened(ClientboundOpenScreenPacket packet, CallbackInfo ci) {
        WardenContainerOps.onOpenScreen(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleContainerContent", at = @At("TAIL"))
    private void dashWardenContents(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        WardenContainerOps.onContainerContent(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleContainerSetSlot", at = @At("TAIL"))
    private void dashWardenSlot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        WardenContainerOps.onContainerSlot(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleSetPlayerInventory", at = @At("TAIL"))
    private void dashWardenInventory(ClientboundSetPlayerInventoryPacket packet, CallbackInfo ci) {
        WardenContainerOps.onPlayerInventory(Minecraft.getInstance(), packet);
    }
}
