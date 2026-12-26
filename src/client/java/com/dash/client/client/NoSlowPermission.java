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
    enum Access {
        NO_WORLD, PRIVATE_WORLD, SOLO_HOST, LAN, REMOTE_DENIED, REMOTE_GRANTED;

        boolean allowed() {
            return this == PRIVATE_WORLD || this == SOLO_HOST || this == REMOTE_GRANTED;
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
                NoSlow.resetFeedback();
            }
        });
    }

    private static void clear() {
        permittedSession = null;
        NoSlow.resetFeedback();
    }

    static Access localAccess(boolean published, boolean owner, int players) {
        if (!published) return Access.PRIVATE_WORLD;
        return owner && players == 1 ? Access.SOLO_HOST : Access.LAN;
    }

    static Access access(Minecraft client) {
        if (client == null) return Access.NO_WORLD;
        var listener = client.getConnection();
        if (listener == null || client.player == null || client.level == null
                || listener != client.player.connection || !listener.getConnection().isConnected()) return Access.NO_WORLD;
        if (!listener.getConnection().isMemoryConnection()) {
            return permittedSession == listener ? Access.REMOTE_GRANTED : Access.REMOTE_DENIED;
        }
        var server = client.getSingleplayerServer();
        if (server == null) return Access.NO_WORLD;
        // Opening the owner's world to LAN (often to enable commands) does not
        // mean a guest has joined. Only the in-process connection reaches here.
        if (!server.isPublished()) return Access.PRIVATE_WORLD;
        var host = server.getSingleplayerProfile();
        boolean owner = host != null && host.id().equals(client.player.getUUID());
        return localAccess(true, owner, server.getPlayerCount());
    }
}
