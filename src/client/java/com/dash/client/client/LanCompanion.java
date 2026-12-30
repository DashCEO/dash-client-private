package com.dash.client.client;

import com.google.common.net.HostAndPort;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.net.Inet4Address;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientLevel;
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
    private ClientPacketListener owner;
    private ClientLevel currentLevel;
    private LanTerrain terrain;
    private boolean f8;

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
            if (pair.owner != null || !paired() || !pair.matches(handler)) {
                fail(mc, "SERVER");
                return;
            }
            pair.owner = handler;
            ClientPlayNetworking.registerReceiver(Policy.TYPE, (policy, context) -> {
                if (!policy.allowed && active == pair && pair.owner == handler) fail(mc, "DENIED");
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            if (active != null && active.owner == handler) stop();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> stop());
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (active == null) return;
            try {
                active.tick(mc);
            } catch (RuntimeException failure) {
                // A failed optional snapshot must never disconnect a player from their world.
                fail(mc, "SCENE");
            }
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("lan-companion", "status"), (gui, dt) -> {
            if (!paired() || active.owner == null) return;
            Minecraft mc = Minecraft.getInstance();
            Component hint = label(granted() ? "handoff" : "view");
            int left = (mc.getWindow().getGuiScaledWidth() - mc.font.width(hint)) / 2;
            gui.fill(left - 4, 32, left + mc.font.width(hint) + 4, 48, 0xDB151525);
            gui.drawString(mc.font, hint, left, 36, granted() ? 0xFFFFCF8A : 0xFF95E7BC);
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
                && mc.level != null && mc.player.isAlive() && owner != null && owner == mc.getConnection();
    }

    private void tick(Minecraft mc) {
        String failure = link.failure();
        if (failure != null) { fail(mc, failure); return; }
        long now = System.nanoTime();
        if (mc.isWindowActive() && InputConstants.isKeyDown(mc.getWindow(), GLFW.GLFW_KEY_F9)) {
            fail(mc, "STOP");
            return;
        }
        if (owner == null || mc.player == null || mc.level == null) {
            if (now - deadline >= 0) fail(mc, "EXPIRED");
            return;
        }
        if (owner != mc.getConnection() || !owner.getConnection().isConnected() || !paired()) {
            fail(mc, "SERVER");
            return;
        }
        boolean visible = inGame(mc);
        boolean pressed = InputConstants.isKeyDown(mc.getWindow(), GLFW.GLFW_KEY_F8);
        if (mc.level != currentLevel) {
            currentLevel = mc.level;
            controls.grant(false, now);
            terrain = new LanTerrain();
            f8 = pressed;
        }
        if (!visible || !mc.isWindowActive() || localInput(mc)) controls.grant(false, now);
        else if (pressed && !f8) toggleControl(mc);
        f8 = pressed;
        controls.advance(now);
        for (byte[] input; (input = link.pollInput()) != null;) controls.apply(mc, input, now);
        if (!link.send(LanPose.capture(mc, controls.serial(), visible))) {
            controls.grant(false, now);
            return;
        }
        if (visible) terrain.send(mc, link::send);
    }

    private static boolean localInput(Minecraft mc) {
        var o = mc.options;
        for (var key : o.keyHotbarSlots) if (key.isDown()) return true;
        return o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown()
                || o.keyJump.isDown() || o.keyShift.isDown() || o.keySprint.isDown()
                || o.keyUse.isDown() || o.keyAttack.isDown();
    }

    static void toggleControl(Minecraft mc) {
        if (paired() && active.inGame(mc) && mc.isWindowActive() && !localInput(mc))
            active.controls.grant(!active.controls.granted(), System.nanoTime());
    }

    public static void localMouseMoved() {
        if (granted()) active.controls.grant(false, System.nanoTime());
    }

    private static boolean controlling() {
        if (!granted()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (active.inGame(mc) && mc.isWindowActive() && !localInput(mc)) return true;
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
