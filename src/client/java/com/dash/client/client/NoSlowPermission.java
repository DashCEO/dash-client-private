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

/** Vanilla servers need no companion mod. A cooperating server may explicitly disable No Slow. */
record NoSlowPermission(boolean granted) implements CustomPacketPayload {
    enum Access {
        NO_WORLD, PRIVATE_WORLD, LAN, MULTIPLAYER, SERVER_DENIED;

        boolean allowed() {
            return this != NO_WORLD && this != SERVER_DENIED;
        }
    }
    static final Type<NoSlowPermission> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("dash-client", "no_slow_v1"));
    static final StreamCodec<RegistryFriendlyByteBuf, NoSlowPermission> CODEC =
            StreamCodec.of((buffer, value) -> buffer.writeBoolean(value.granted()), buffer -> {
                if (buffer.readableBytes() == 1) return new NoSlowPermission(buffer.readUnsignedByte() == 1);
                buffer.skipBytes(buffer.readableBytes());
                return new NoSlowPermission(false);
            });

    private static ClientPacketListener deniedSession;

    @Override
    public Type<NoSlowPermission> type() { return TYPE; }

    static void register() {
        PayloadTypeRegistry.playS2C().register(TYPE, CODEC);
        ClientPlayConnectionEvents.INIT.register((handler, client) -> {
            clear();
            ClientPlayNetworking.registerReceiver(TYPE, (permission, context) -> {
                if (client.getConnection() != handler || client.player == null
                        || client.player != context.player() || handler != client.player.connection
                        || !handler.getConnection().isConnected()) return;
                deniedSession = permission.granted() ? null : handler;
                NoSlow.resetFeedback();
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (client.getConnection() == null || client.getConnection() == handler || handler == deniedSession) clear();
        });
    }

    private static void clear() {
        deniedSession = null;
        NoSlow.resetFeedback();
    }

    static Access sessionAccess(boolean integrated, boolean published, boolean denied) {
        if (denied) return Access.SERVER_DENIED;
        if (!integrated) return Access.MULTIPLAYER;
        return published ? Access.LAN : Access.PRIVATE_WORLD;
    }

    static Access access(Minecraft client) {
        if (client == null || client.player == null || client.level == null) return Access.NO_WORLD;
        var listener = client.getConnection();
        if (listener == null || listener != client.player.connection || client.player.level() != client.level
                || !listener.getConnection().isConnected()) return Access.NO_WORLD;
        var server = client.getSingleplayerServer();
        return sessionAccess(listener.getConnection().isMemoryConnection(), server != null && server.isPublished(),
                deniedSession == listener);
    }
}
