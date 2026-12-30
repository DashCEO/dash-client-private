package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import java.io.IOException;
import java.net.Inet4Address;
import java.nio.ByteBuffer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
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
    private final LanPublisher.Login login;
    private final MirrorViewer viewer;
    private LanScene scene;
    private LanPublisher publisher;
    private MirrorSession(MirrorLink link, ClientPacketListener owner, MirrorViewer viewer) {
        this.link = link;
        this.login = owner == null ? null : new LanPublisher.Login(owner);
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
        ClientPlayConnectionEvents.DISCONNECT.register((connection, mc) -> mc.execute(() -> {
            if (hosting() && live.login.owns(connection) && !connection.getConnection().isConnected()) stop();
        }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> stop());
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

    static boolean hosting() { return live != null && live.login != null; }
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
        else if (login != null && mc.player != null)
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
                && mc.player.isAlive() && login != null && login.live(mc) && !SaveMode.isPaused();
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
        if (login == null) {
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
        long now = System.nanoTime();
        var phase = login.phase(mc, now);
        if (phase == LanPublisher.Phase.ENDED || (!mc.hasSingleplayerServer() && DoubleSession.blocked())) {
            fail(mc, "SERVER");
            return;
        }
        if (phase == LanPublisher.Phase.LOADING) {
            controls.grant(false, now);
            if (publisher != null) publisher.suspend();
            return;
        }
        if (!eligible(mc)) { fail(mc, "SERVER"); return; }
        if (!link.connected()) return;
        long sent = video.lastSent();
        boolean visible = inGame(mc) && (publisher != null || sent != 0 && now - sent < 500_000_000L);
        if (!visible || !mc.isWindowActive() || LanPublisher.localInput(mc)) controls.grant(false, now);
        if (publisher != null) {
            try {
                if (publisher.changeLevel(mc)) controls.grant(false, now);
                publisher.publish(mc, link, controls, now, visible);
            } catch (RuntimeException failure) {
                LanPublisher.reportFailure(failure);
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

    // A press and a release can both happen between client ticks. Only the host can grant control.
    public static boolean hostKey(Minecraft mc, int key, int action) {
        if (!hosting() || !mc.isWindowActive() || action == GLFW.GLFW_RELEASE) return false;
        if (key == GLFW.GLFW_KEY_F9) {
            if (action == GLFW.GLFW_PRESS) stop();
            return true;
        }
        if (key != GLFW.GLFW_KEY_F8 || !connected() || mc.screen != null) return false;
        if (action == GLFW.GLFW_PRESS) toggleControl(mc);
        return true;
    }

    static void toggleControl(Minecraft mc) {
        if (!hosting()) return;
        if (granted()) live.controls.grant(false, System.nanoTime());
        else if (connected() && eligible(mc) && live.inGame(mc) && mc.isWindowActive() && !LanPublisher.localInput(mc))
            live.controls.grant(true, System.nanoTime());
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
