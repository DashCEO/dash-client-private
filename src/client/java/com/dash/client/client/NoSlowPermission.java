package com.dash.client.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Optional play S2C payload dash-client:no_slow_v1. Only a single byte 01 grants permission. */
record NoSlowPermission(boolean granted) implements CustomPacketPayload {
    static final Type<NoSlowPermission> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("dash-client", "no_slow_v1"));
    static final StreamCodec<RegistryFriendlyByteBuf, NoSlowPermission> CODEC =
            StreamCodec.of((buffer, value) -> buffer.writeBoolean(value.granted()), buffer -> {
                if (buffer.readableBytes() == 1) return new NoSlowPermission(buffer.readUnsignedByte() == 1);
                buffer.skipBytes(buffer.readableBytes());
                return new NoSlowPermission(false);
            });

    private static ClientPacketListener permittedSession;

    @Override
    public Type<NoSlowPermission> type() { return TYPE; }

    static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
        ClientPlayConnectionEvents.INIT.register((handler, client) -> clear());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> clear());
        ClientPlayNetworking.registerGlobalReceiver(TYPE, (permission, context) -> {
            var client = context.client();
            var listener = client.getConnection();
            if (listener != null && client.player != null && client.player == context.player()
                    && listener == client.player.connection) {
                permittedSession = permission.granted() ? listener : null;
            }
        });
    }

    private static void clear() {
        permittedSession = null;
        NoSlow.clearSample();
    }

    static boolean allowed(Minecraft client) {
        var listener = client.getConnection();
        if (listener == null || client.player == null || client.level == null
                || listener != client.player.connection || !listener.getConnection().isConnected()) return false;
        if (!listener.getConnection().isMemoryConnection()) return permittedSession == listener;
        var server = client.getSingleplayerServer();
        return server != null && !server.isPublished();
    }
}
