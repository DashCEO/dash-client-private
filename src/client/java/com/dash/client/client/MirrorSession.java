package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.net.Inet4Address;
import java.nio.ByteBuffer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Input;
import org.lwjgl.glfw.GLFW;

/** One normal Minecraft connection. Only the explicitly shared world view leaves the host. */
public final class MirrorSession {
    private static MirrorSession live;
    private static boolean openRequested;
    private static String lastFailure;
    private final MirrorLink link;
    private final MirrorVideo video = new MirrorVideo();
    private final MirrorControls controls = new MirrorControls();
    private final ClientPacketListener owner;
    private final MirrorViewer viewer;
    private LanScene scene;
    private boolean wasConnected, f8;
    private LanPublisher publisher;
    private MirrorSession(MirrorLink link, ClientPacketListener owner, MirrorViewer viewer) {
        this.link = link;
        this.owner = owner;
        this.viewer = viewer;
    }

    static void register() {
        ClientSendMessageEvents.ALLOW_COMMAND.register(command -> {
            if (!command.trim().equalsIgnoreCase("dashmirror")) return true;
            openRequested = !SaveMode.isPaused();
            return false;
        });
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (openRequested) {
                openRequested = false;
                if (mc.player != null && mc.screen == null && !SaveMode.isPaused()) mc.setScreen(new MirrorHostScreen());
            }
            if (live != null) live.tick(mc);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((connection, mc) -> {
            if (live != null && live.owner == connection) stop();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> stop());
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("dash-client", "mirror_status"), (g, delta) -> {
            if (!hosting()) return;
            Minecraft mc = Minecraft.getInstance();
            String hint = !connected() ? "LAN  ·  /dashmirror" : live.controls.granted()
                    ? text("ПК 2 керує · F8 повернути · F9 стоп", "ПК 2 управляет · F8 вернуть · F9 стоп", "PC 2 in control · F8 reclaim · F9 stop")
                    : text("Перегляд · F8 передати · F9 стоп", "Просмотр · F8 передать · F9 стоп", "Watching · F8 hand over · F9 stop");
            int x = (mc.getWindow().getGuiScaledWidth() - mc.font.width(hint)) / 2;
            g.fill(x - 5, 34, x + mc.font.width(hint) + 5, 49, 0xC510101A);
            g.drawString(mc.font, hint, x, 37, live.controls.granted() ? 0xFFFFCA80 : 0xFF90EBC7);
        });
    }

    static boolean eligible(Minecraft mc) {
        if (SaveMode.isPaused() || mc.level == null || mc.player == null || mc.getConnection() == null) return false;
        var server = mc.getCurrentServer();
        if (server == null) return mc.hasSingleplayerServer();
        return !DoubleSession.blocked() && DoubleSession.selection().matches(server.ip);
    }

    static void host(Minecraft mc, Inet4Address bind) throws IOException {
        if (live != null || !eligible(mc)) throw new IOException("SERVER");
        lastFailure = null;
        live = new MirrorSession(MirrorLink.host(bind, 0), mc.getConnection(), null);
    }

    static void hostScene(Minecraft mc, Inet4Address bind) throws IOException {
        if (live != null || !eligible(mc)) throw new IOException("SERVER");
        lastFailure = null;
        live = new MirrorSession(MirrorLink.hostScene(bind, 0), mc.getConnection(), null);
        live.publisher = new LanPublisher();
    }

    static boolean sendingScene() { return hosting() && live.publisher != null; }

    static void join(Minecraft mc, String invitation, MirrorViewer view) throws IOException {
        if (live != null || SaveMode.isPaused() || mc.level != null || mc.getConnection() != null)
            throw new IOException("BUSY");
        lastFailure = null;
        boolean scene = invitation != null && invitation.strip().startsWith("lan2:");
        live = new MirrorSession(scene ? MirrorLink.joinScene(invitation) : MirrorLink.join(invitation), null, view);
        if (scene) live.scene = new LanScene();
        mc.setScreen(view);
    }

    static boolean hosting() { return live != null && live.owner != null; }
    static boolean viewingScene() { return live != null && live.scene != null; }
    static boolean localView(Minecraft mc) {
        return viewingScene() && mc.screen == live.viewer && live.scene.fresh();
    }

    static boolean held(KeyMapping key) {
        return viewingScene() && live.viewer.held(key);
    }
    static boolean connected() { return live != null && live.link.connected(); }
    static String invitation() { return hosting() ? live.link.invite() : null; }
    static String failure() { return lastFailure; }
    static boolean granted() { return hosting() && live.controls.granted(); }

    static void stop() {
        MirrorSession session = live;
        live = null;
        if (session == null) return;
        session.controls.grant(false, System.nanoTime());
        session.link.close();
        session.video.close();
        if (session.scene != null) {
            session.viewer.resetLocal();
            TargetEsp.clear();
            TargetActivity.reset();
            DashHudLayout.clearTransient();
            NoRender.clearView();
            session.scene.close();
        }
    }

    private void fail(Minecraft mc, String reason) {
        lastFailure = reason;
        stop();
        if (viewer != null && (mc.screen == viewer || viewer.inSettings())) {
            viewer.disconnected(reason);
            if (mc.screen != viewer && !SaveMode.isPaused()) mc.setScreen(viewer);
        }
        else if (owner != null && mc.player != null)
            mc.gui.setOverlayMessage(Component.literal("Double Session · " + message(reason)), false);
    }

    static String message(String reason) {
        return switch (reason) {
            case "SCENE" -> text("Не вдалося відкрити світ LAN", "Не удалось открыть мир LAN", "Could not open LAN scene");
            case "EXPIRED" -> text("Створи новий код", "Создай новый код", "Create a new invitation");
            case "ADDRESS", "INVITE", "AUTH" -> text("Перевір код LAN", "Проверь код LAN", "Check the LAN code");
            case "BIND", "CONNECT" -> text("Перевір мережу й код", "Проверь сеть и код", "Check LAN and invitation");
            case "SERVER" -> text("Перевір вибраний сервер", "Проверь выбранный сервер", "Check selected server");
            case "VIDEO", "capture", "encode", "decode", "display" ->
                    text("Помилка відео", "Ошибка видео", "Video failed");
            default -> text("Сеанс завершено", "Сеанс завершён", "Session ended");
        };
    }

    private boolean inGame(Minecraft mc) {
        return mc.screen == null && mc.getOverlay() == null && !mc.isPaused() && mc.player != null
                && mc.player.isAlive() && owner == mc.getConnection() && !SaveMode.isPaused();
    }

    public static void capture() {
        if (!hosting() || sendingScene() || !connected()) return;
        Minecraft mc = Minecraft.getInstance();
        MirrorSession s = live;
        if (s.inGame(mc) && mc.level != null && (mc.getCurrentServer() == null || !DoubleSession.blocked())) {
            s.video.capture(mc, s.link::send);
        }
    }

    private void tick(Minecraft mc) {
        String error = link.failure() != null ? link.failure() : video.failure();
        if (error != null || SaveMode.isPaused()) { fail(mc, error == null ? "PAUSED" : error); return; }
        if (owner == null) {
            if (mc.screen != viewer) {
                if (scene == null || !viewer.inSettings()) { stop(); return; }
                // Child settings pages may dismiss directly to the game.
                if (mc.screen == null) mc.setScreen(viewer);
                else if (!mc.screen.getClass().getPackageName().equals(MirrorSession.class.getPackageName())) {
                    stop();
                    return;
                }
            }
            if (scene == null && mc.level != null) { stop(); return; }
            if (!link.connected()) return;
            if (scene != null) {
                try {
                    scene.update(link, viewer);
                } catch (IOException | RuntimeException errorInScene) {
                    com.mojang.logging.LogUtils.getLogger().warn("LAN scene failed", errorInScene);
                    fail(mc, "SCENE");
                }
                return;
            }
            byte[] image = null;
            for (byte[] f; (f = link.poll()) != null;) {
                if (f[0] == 2) image = f;
                else if (f[0] == 1 && f.length == 9) viewer.status(ByteBuffer.wrap(f));
                else { fail(mc, "PROTOCOL"); return; }
            }
            if (image != null) video.accept(image);
            viewer.transmit(link);
            return;
        }
        if (mc.getConnection() != owner || !eligible(mc)) { fail(mc, "SERVER"); return; }
        if (mc.isWindowActive() && InputConstants.isKeyDown(mc.getWindow(), GLFW.GLFW_KEY_F9)) {
            stop();
            return;
        }
        if (!link.connected()) return;
        long now = System.nanoTime();
        long sent = video.lastSent();
        boolean visible = inGame(mc) && (publisher != null || sent != 0 && now - sent < 500_000_000L);
        boolean pressed = InputConstants.isKeyDown(mc.getWindow(), GLFW.GLFW_KEY_F8);
        if (!wasConnected) {
            wasConnected = true;
            f8 = pressed;
            mc.gui.setOverlayMessage(Component.literal(text("Другий ПК підключено · F8 передає керування",
                    "Второй ПК подключён · F8 передаёт управление", "PC 2 connected · F8 hands over control")), false);
        }
        if (publisher != null && publisher.changeLevel(mc)) {
            controls.grant(false, now);
            f8 = pressed;
        }
        if (!visible || !mc.isWindowActive() || LanPublisher.localInput(mc)) controls.grant(false, now);
        else if (pressed && !f8) toggleControl(mc);
        f8 = pressed;
        if (publisher != null) {
            try {
                publisher.publish(mc, link, controls, now, visible);
            } catch (RuntimeException failure) {
                fail(mc, "SCENE");
            }
            return;
        }
        controls.advance(now);
        for (byte[] input; (input = link.pollInput()) != null;) controls.apply(mc, input, now);
        var player = mc.player;
        link.send(ByteBuffer.allocate(9).put((byte)1).putInt(controls.serial()).put((byte)(visible ? 1 : 0))
                .put((byte)player.getInventory().getSelectedSlot()).put((byte)Math.clamp((int)Math.ceil(player.getHealth()), 0, 255))
                .put((byte)player.getFoodData().getFoodLevel()).array());
    }

    static void toggleControl(Minecraft mc) {
        if (hosting() && connected() && live.inGame(mc) && mc.isWindowActive() && !LanPublisher.localInput(mc))
            live.controls.grant(!live.controls.granted(), System.nanoTime());
    }

    public static void localMouseMoved() {
        if (granted()) live.controls.grant(false, System.nanoTime());
    }

    private static boolean controlling() {
        if (!granted()) return false;
        var mc = Minecraft.getInstance();
        if (connected() && live.inGame(mc) && mc.isWindowActive() && !LanPublisher.localInput(mc)) return true;
        live.controls.grant(false, System.nanoTime());
        return false;
    }

    public static boolean down(KeyMapping k) {
        return controlling() && live.controls.down(MirrorControls.binding(Minecraft.getInstance().options, k));
    }

    public static boolean click(KeyMapping k) {
        return controlling() && live.controls.click(MirrorControls.binding(Minecraft.getInstance().options, k));
    }

    public static Input movement(Input local) {
        return controlling() ? live.controls.movement(local) : local;
    }

    static boolean hasRecentFrame(MirrorViewer screen) {
        return live != null && live.viewer == screen && (live.scene != null ? live.scene.fresh() : live.video.recent());
    }

    static boolean draw(MirrorViewer screen, net.minecraft.client.gui.GuiGraphics g, int w, int h) {
        return live != null && live.viewer == screen && live.video.draw(g, w, h);
    }
}
