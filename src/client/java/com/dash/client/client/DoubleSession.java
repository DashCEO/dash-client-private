package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.google.common.net.HostAndPort;
import com.google.common.net.InetAddresses;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.net.IDN;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Server capabilities are learned during an ordinary login. Never attempts a second login. */
public final class DoubleSession {
    private static final String FILE = "dash-double-session.properties";
    private static Selection selected = new Selection("", false);
    private static Support last = Support.UNKNOWN;
    private static long receivedAt;
    private static final long MAX_AGE = TimeUnit.MINUTES.toNanos(5);

    private DoubleSession() {}

    record Selection(String address, boolean enabled) {
        Selection {
            address = endpoint(address);
            if (enabled && address.isEmpty()) throw new IllegalArgumentException("Missing server");
        }

        boolean matches(String server) {
            if (!enabled || server == null) return false;
            try {
                return address.equals(endpoint(server));
            } catch (IllegalArgumentException malformed) {
                return false;
            }
        }
    }

    // Parse names and literals without DNS. A port is part of the selection, even with SRV routing.
    static String endpoint(String input) {
        String value = input.strip();
        if (value.isEmpty()) return "";
        if (value.length() > 261 || value.endsWith(":") && !value.endsWith("::")
                || value.indexOf('%') >= 0 || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid server");
        HostAndPort parsed = HostAndPort.fromString(value);
        int port = parsed.getPortOrDefault(25565);
        if (port < 1) throw new IllegalArgumentException("Invalid port");
        String host = parsed.getHost();
        if (InetAddresses.isInetAddress(host)) {
            host = InetAddresses.toAddrString(InetAddresses.forString(host));
        } else {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (host.isBlank() || host.length() > 253 || host.matches("[0-9.]+"))
                throw new IllegalArgumentException("Invalid hostname");
        }
        return HostAndPort.fromParts(host, port).toString();
    }

    enum Support {
        UNKNOWN, SUPPORTED, UNSUPPORTED;

        String label() {
            return switch (this) {
                case UNKNOWN -> text("Підтримку не підтверджено", "Поддержка не подтверждена", "Support unconfirmed");
                case SUPPORTED -> text("Сервер підтвердив підтримку", "Сервер подтвердил поддержку", "Server confirmed support");
                case UNSUPPORTED -> text("Сервер не підтримує Double Session", "Сервер не поддерживает Double Session",
                        "Server does not support Double Session");
            };
        }
    }

    // Opt-in Dash protocol. One byte from a cooperating server: 1 allowed, 0 denied.
    // Server banners, an ordinary ping and a successful first connection prove nothing.
    record Declaration(Support support) implements CustomPacketPayload {
        static final Type<Declaration> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dash-client", "double_session_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Declaration> CODEC = StreamCodec.of(
                (buf, msg) -> buf.writeByte(switch (msg.support) {
                    case SUPPORTED -> 1;
                    case UNSUPPORTED -> 0;
                    case UNKNOWN -> 255;
                }),
                buf -> {
                    if (buf.readableBytes() != 1) {
                        buf.skipBytes(buf.readableBytes());
                        return new Declaration(Support.UNKNOWN);
                    }
                    return new Declaration(switch (buf.readUnsignedByte()) {
                        case 1 -> Support.SUPPORTED;
                        case 0 -> Support.UNSUPPORTED;
                        default -> Support.UNKNOWN;
                    });
                });

        @Override public Type<Declaration> type() { return TYPE; }
    }

    static void register() {
        try {
            var config = InventoryBindSupport.load(InventoryBindSupport.configFile(FILE));
            selected = new Selection(config.getProperty("server", ""), Boolean.parseBoolean(config.getProperty("enabled")));
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            LogUtils.getLogger().warn("Double Session preferences unreadable, using disabled state");
        }
        MirrorSession.register();
        PayloadTypeRegistry.playS2C().register(Declaration.TYPE, Declaration.CODEC);
        ClientPlayConnectionEvents.INIT.register((handler, client) -> {
            var data = handler.getServerData();
            if (SaveMode.isPaused() || data == null || !selected.matches(data.ip)) return;
            last = Support.UNKNOWN;
            String peer = selected.address;
            ClientPlayNetworking.registerReceiver(Declaration.TYPE, (message, context) -> {
                if (SaveMode.isPaused() || client.getConnection() != handler || client.player == null
                        || context.player() != client.player || !handler.getConnection().isConnected()
                        || !selected.matches(peer)) return;
                if (remember(peer, message.support, System.nanoTime())) {
                    client.player.displayClientMessage(Component.literal("Double Session · " + last.label()), false);
                }
            });
        });
    }

    static boolean blocked() { return last == Support.UNSUPPORTED; }

    static Selection selection() { return selected; }

    static void save(Selection next) throws IOException {
        if (SaveMode.isPaused()) throw new IOException("DashClient is paused");
        var config = new Properties();
        config.setProperty("server", next.address);
        config.setProperty("enabled", Boolean.toString(next.enabled));
        InventoryBindSupport.save(InventoryBindSupport.configFile(FILE), config, "DashClient Double Session");
        if (!selected.equals(next)) last = Support.UNKNOWN;
        selected = next;
    }

    static boolean remember(String peer, Support support, long now) {
        if (!selected.matches(peer)) return false;
        boolean changed = support != last;
        last = support;
        receivedAt = now;
        return changed;
    }

    static Support status(String address, long now) {
        return selected.matches(address) && now - receivedAt >= 0 && now - receivedAt < MAX_AGE
                ? last : Support.UNKNOWN;
    }
}
