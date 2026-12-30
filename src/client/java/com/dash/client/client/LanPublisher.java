package com.dash.client.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import org.lwjgl.glfw.GLFW;

/** Both hosts publish exactly the same bounded view. The actual server connection stays on the host. */
final class LanPublisher {
    // Old clients ignore the negative input echo. Never send a new frame kind until opted in.
    private static final byte[] SUPPORTS_RESET = ByteBuffer.allocate(12).putInt(-1).putLong(0x4441534852535401L).array();
    private ClientLevel level;
    private LocalPlayer player;
    private LanPose.Layout layout;
    private LanTerrain terrain;
    private boolean shareHud, supportsReset, resetPending;
    private int hudTicks;

    enum Phase { LIVE, LOADING, ENDED }

    /** A configuration round replaces the play listener, but not the actual authenticated login. */
    static final class Login {
        private final Connection channel;
        private final UUID profile;
        private final String address;
        private long waitingSince;

        Login(ClientPacketListener handler) {
            channel = handler.getConnection();
            profile = handler.getLocalGameProfile().id();
            address = handler.getServerData() == null ? null : handler.getServerData().ip;
        }

        boolean owns(ClientPacketListener handler) {
            return handler != null && handler.getConnection() == channel;
        }

        boolean matches(ClientPacketListener handler) {
            return owns(handler) && channel.isConnected() && profile.equals(handler.getLocalGameProfile().id())
                    && Objects.equals(address, handler.getServerData() == null ? null : handler.getServerData().ip);
        }

        boolean live(Minecraft mc) {
            var handler = mc.getConnection();
            return matches(handler) && channel.getPacketListener() == handler && mc.level != null
                    && handler.getLevel() == mc.level && mc.player != null && mc.player.level() == mc.level;
        }

        Phase phase(Minecraft mc, long now) {
            if (!channel.isConnected()) return Phase.ENDED;
            if (live(mc)) {
                waitingSince = 0;
                return Phase.LIVE;
            }
            var listener = channel.getPacketListener();
            if (mc.getConnection() != null && !matches(mc.getConnection())) return Phase.ENDED;
            if (!(listener instanceof ClientConfigurationPacketListenerImpl)
                    && !(listener instanceof ClientPacketListener play && matches(play))) return Phase.ENDED;
            if (waitingSince == 0) waitingSince = now;
            return now - waitingSince < TimeUnit.SECONDS.toNanos(60) ? Phase.LOADING : Phase.ENDED;
        }
    }

    static boolean requestSnapshot(MirrorLink link) {
        return link.sendInput(SUPPORTS_RESET) && link.sendInput(LanHud.request());
    }

    void suspend() {
        if (level != null) resetPending = true;
        level = null;
        player = null;
        terrain = null;
        layout = null;
        hudTicks = 0;
    }

    boolean changeLevel(Minecraft mc) {
        int section = mc.player.blockPosition().getY() >> 4;
        if (level == mc.level && player == mc.player && layout.covers(level.getMinSectionY(),
                level.getSectionsCount(), section)) return false;
        suspend();
        level = mc.level;
        player = mc.player;
        layout = LanPose.Layout.forWorld(level, section);
        terrain = new LanTerrain();
        return true;
    }

    void publish(Minecraft mc, MirrorLink link, MirrorControls controls, long now, boolean visible) {
        controls.advance(now);
        for (byte[] input; (input = link.pollInput()) != null;) {
            if (Arrays.equals(input, SUPPORTS_RESET)) supportsReset = true;
            else if (LanHud.requested(input)) shareHud = true;
            else controls.apply(mc, input, now);
        }
        // FIFO boundary: no terrain for the new level until the reset and its pose were accepted.
        if (resetPending && supportsReset) {
            if (!link.resetScene()) {
                controls.grant(false, now);
                return;
            }
            resetPending = false;
            terrain = new LanTerrain();
            hudTicks = 0;
        }
        if (!link.send(LanPose.capture(mc, controls.serial(), visible, layout))) {
            controls.grant(false, now);
            return;
        }
        if (!visible) {
            hudTicks = 0;
            return;
        }
        // A 1.0.62 viewer doesn't request or understand extended HUD frames.
        if (shareHud && hudTicks-- <= 0 && link.send(LanHud.capture(mc))) hudTicks = 1;
        terrain.send(mc, layout, link::sendTerrain);
    }

    static void reportFailure(RuntimeException failure) {
        // Stack location is enough to diagnose capture errors. Messages can contain server data.
        var trace = failure.getStackTrace();
        String location = trace.length == 0 ? "unknown" : trace[0].getClassName() + "." + trace[0].getMethodName()
                + ":" + trace[0].getLineNumber();
        com.mojang.logging.LogUtils.getLogger().warn("LAN snapshot failed: {} at {}",
                failure.getClass().getSimpleName(), location);
    }

    private static boolean pressed(Minecraft mc, KeyMapping binding, boolean toggle) {
        if (!toggle) return binding.isDown();
        // A toggled sprint/sneak remains logically down after key-up. Only physical input
        // should cancel a handoff. Keep the user's bindings and toggle state untouched.
        var key = KeyBindingHelper.getBoundKeyOf(binding);
        if (key.getValue() < 0) return false;
        if (key.getType() == InputConstants.Type.MOUSE)
            return GLFW.glfwGetMouseButton(mc.getWindow().handle(), key.getValue()) == GLFW.GLFW_PRESS;
        if (key.getType() == InputConstants.Type.KEYSYM)
            return InputConstants.isKeyDown(mc.getWindow(), key.getValue());
        return binding.isDown();
    }

    static boolean localInput(Minecraft mc) {
        var o = mc.options;
        for (var key : o.keyHotbarSlots) if (key.isDown()) return true;
        return o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown()
                || o.keyJump.isDown() || pressed(mc, o.keyShift, o.toggleCrouch().get())
                || pressed(mc, o.keySprint, o.toggleSprint().get())
                || o.keyUse.isDown() || o.keyAttack.isDown();
    }
}
