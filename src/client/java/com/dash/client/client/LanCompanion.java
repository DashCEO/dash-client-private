package com.dash.client.client;

import com.google.common.net.HostAndPort;
import java.io.IOException;
import java.net.Inet4Address;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Input;
import org.lwjgl.glfw.GLFW;

/** Optional, standalone PC 2 Fabric host. Normal Minecraft owns the only server connection. */
public final class LanCompanion implements ClientModInitializer {
    private static LanCompanion active;
    private static String error;
    private final MirrorControls controls = new MirrorControls();
    private MirrorLink link;
    private String server;
    private long deadline;
    private LanPublisher.Login login;
    private final LanPublisher publisher = new LanPublisher();

    @Override public void onInitializeClient() {
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            if (!(screen instanceof JoinMultiplayerScreen menu)) return;
            Button share = Button.builder(buttonLabel(), b -> mc.setScreen(
                    new LanPairScreen(menu, active() ? active.server : selectedServer(menu))))
                    .bounds(6, 5, Math.min(108, width / 3 - 6), 20).build();
            Screens.getButtons(menu).add(share);
            ScreenEvents.afterTick(menu).register(current -> {
                Component next = buttonLabel();
                if (!next.equals(share.getMessage())) share.setMessage(next);
            });
        });
        PayloadTypeRegistry.playS2C().register(Policy.TYPE, Policy.CODEC);
        ClientPlayConnectionEvents.INIT.register((handler, mc) -> {
            LanCompanion pair = active;
            if (pair == null) return;
            if (!paired() || !pair.matches(handler) || pair.login != null && !pair.login.matches(handler)) {
                fail(mc, "SERVER");
                return;
            }
            if (pair.login == null) pair.login = new LanPublisher.Login(handler);
            ClientPlayNetworking.registerReceiver(Policy.TYPE, (policy, context) -> {
                if (!policy.allowed && active == pair && pair.login.owns(handler)) fail(mc, "DENIED");
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> mc.execute(() -> {
            if (active != null && active.login != null && active.login.owns(handler)
                    && !handler.getConnection().isConnected()) stop();
        }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            if (mc.screen instanceof LanCompanionViewer viewer) viewer.endView();
            stop();
        });
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (active == null) return;
            try {
                active.tick(mc);
            } catch (RuntimeException failure) {
                // A failed optional snapshot must never disconnect a player from their world.
                LanPublisher.reportFailure(failure);
                fail(mc, "SCENE");
            }
        });
    }

    // Same one-byte server declaration as Double Session. Do not send a custom login request.
    private record Policy(boolean allowed) implements CustomPacketPayload {
        static final Type<Policy> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dash-client", "double_session_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Policy> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeByte(p.allowed ? 1 : 0), buf -> {
                    boolean accepted = buf.readableBytes() == 1 && buf.readUnsignedByte() == 1;
                    buf.skipBytes(buf.readableBytes());
                    return new Policy(accepted);
                });
        @Override public Type<Policy> type() { return TYPE; }
    }

    static Component label(String key) { return Component.translatable("lan_companion." + key); }
    private static Component buttonLabel() {
        return label(paired() ? "ready" : active() ? "waiting" : "open");
    }

    private static String selectedServer(JoinMultiplayerScreen menu) {
        for (var child : menu.children()) {
            if (child instanceof ServerSelectionList list &&
                    list.getSelected() instanceof ServerSelectionList.OnlineServerEntry entry)
                return entry.getServerData().ip;
        }
        return "";
    }

    static String endpoint(String address) {
        if (address == null || address.isBlank() || address.length() > 261 || address.endsWith(":")
                || address.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))
                || !ServerAddress.isValidAddress(address)) throw new IllegalArgumentException();
        var parsed = HostAndPort.fromString(address);
        int port = parsed.getPortOrDefault(25565);
        if (parsed.getHost().isBlank() || port < 1) throw new IllegalArgumentException();
        return HostAndPort.fromParts(parsed.getHost().toLowerCase(Locale.ROOT), port).toString();
    }

    private boolean matches(ClientPacketListener handler) {
        if (server.isEmpty()) return handler.getConnection().isMemoryConnection();
        var data = handler.getServerData();
        if (data == null || data.isRealm()) return false;
        try { return server.equals(endpoint(data.ip)); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    // Called explicitly by the pairing panel before joining. Empty address is reserved for loopback QA.
    static void start(Minecraft mc, Inet4Address bind, String address) throws IOException {
        if (active() || mc.level != null || mc.getConnection() != null) throw new IOException("BUSY");
        LanCompanion pair = new LanCompanion();
        pair.server = address.isEmpty() && bind.isLoopbackAddress() ? "" : endpoint(address);
        pair.deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        pair.link = MirrorLink.hostScene(bind, 0);
        error = null;
        active = pair;
    }

    static boolean active() { return active != null; }
    static boolean paired() { return active() && active.link.connected(); }
    static boolean granted() { return paired() && active.controls.granted(); }
    static String invitation() { return active() ? active.link.invite() : null; }
    static String failure() { return error; }

    static void stop() {
        LanCompanion pair = active;
        active = null;
        if (pair == null) return;
        pair.controls.grant(false, System.nanoTime());
        pair.link.close();
    }

    private static void fail(Minecraft mc, String reason) {
        error = reason;
        stop();
        if (mc.player != null) mc.gui.setOverlayMessage(label("DENIED".equals(reason) ? "denied" : "ended"), false);
    }

    private boolean inGame(Minecraft mc) {
        return mc.screen == null && mc.getOverlay() == null && !mc.isPaused() && mc.player != null
                && mc.level != null && mc.player.isAlive() && login != null && login.live(mc);
    }

    private void tick(Minecraft mc) {
        String failure = link.failure();
        if (failure != null) { fail(mc, failure); return; }
        long now = System.nanoTime();
        if (login == null) {
            if (now - deadline >= 0) fail(mc, "EXPIRED");
            return;
        }
        var phase = login.phase(mc, now);
        if (phase == LanPublisher.Phase.ENDED || !paired()) {
            fail(mc, "SERVER");
            return;
        }
        if (phase == LanPublisher.Phase.LOADING) {
            controls.grant(false, now);
            publisher.suspend();
            return;
        }
        boolean visible = inGame(mc);
        if (publisher.changeLevel(mc) || !visible || !mc.isWindowActive() || LanPublisher.localInput(mc))
            controls.grant(false, now);
        publisher.publish(mc, link, controls, now, visible);
    }

    public static boolean hostKey(Minecraft mc, int key, int action) {
        if (active == null || !mc.isWindowActive() || action == GLFW.GLFW_RELEASE) return false;
        if (key == GLFW.GLFW_KEY_F9) {
            if (action == GLFW.GLFW_PRESS) fail(mc, "STOP");
            return true;
        }
        if (key != GLFW.GLFW_KEY_F8 || !paired() || mc.screen != null) return false;
        if (action == GLFW.GLFW_PRESS) toggleControl(mc);
        return true;
    }

    static void toggleControl(Minecraft mc) {
        if (granted()) active.controls.grant(false, System.nanoTime());
        else if (paired() && active.inGame(mc) && mc.isWindowActive() && !LanPublisher.localInput(mc))
            active.controls.grant(true, System.nanoTime());
    }

    public static void localMouseMoved() {
        if (granted()) active.controls.grant(false, System.nanoTime());
    }

    private static boolean controlling() {
        if (!granted()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (active.inGame(mc) && mc.isWindowActive() && !LanPublisher.localInput(mc)) return true;
        active.controls.grant(false, System.nanoTime());
        return false;
    }

    public static boolean down(KeyMapping k) {
        return controlling() && active.controls.down(MirrorControls.binding(Minecraft.getInstance().options, k));
    }

    public static boolean click(KeyMapping k) {
        return controlling() && active.controls.click(MirrorControls.binding(Minecraft.getInstance().options, k));
    }

    public static Input movement(Input original) {
        return controlling() ? active.controls.movement(original) : original;
    }
}
