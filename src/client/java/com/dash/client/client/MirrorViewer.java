package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.ByteBuffer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** The view may use a display-only ClientLevel. It never signs in to a game server. */
final class MirrorViewer extends Screen {
    private final Screen back;
    private int serial, keys, taps, slot, health, food;
    private boolean visible, shown, locked, haveMouse;
    private double lastX, lastY, dx, dy;
    private long statusAt;
    private String reason;
    private KeyMapping[] bindings;

    MirrorViewer(Screen back) {
        super(Component.literal("Double Session · LAN"));
        this.back = back;
    }

    @Override protected void init() {
        var o = minecraft.options;
        bindings = new KeyMapping[] {o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keyShift,
                o.keySprint, o.keyUse, o.keyAttack, o.keyHotbarSlots[0], o.keyHotbarSlots[1], o.keyHotbarSlots[2],
                o.keyHotbarSlots[3], o.keyHotbarSlots[4], o.keyHotbarSlots[5], o.keyHotbarSlots[6],
                o.keyHotbarSlots[7], o.keyHotbarSlots[8]};
        reset();
    }

    void status(ByteBuffer b) {
        b.get();
        serial = b.getInt();
        visible = b.get() == 1;
        slot = Math.min(8, Byte.toUnsignedInt(b.get()));
        health = Byte.toUnsignedInt(b.get());
        food = Byte.toUnsignedInt(b.get());
        statusAt = System.nanoTime();
    }

    boolean hasVideo() { return shown; }
    void status(LanPose sample) {
        serial = sample.serial();
        visible = sample.visible();
        health = sample.health();
        food = sample.food();
        slot = sample.slot();
        statusAt = System.nanoTime();
    }
    @Override public boolean isPauseScreen() { return false; }
    boolean hasControl() { return locked; }
    void disconnected(String code) { reason = MirrorSession.message(code); reset(); }

    private boolean fresh() {
        long now = System.nanoTime();
        return visible && now - statusAt < 400_000_000L;
    }

    private void lock(boolean want) {
        if (locked == want) return;
        var w = minecraft.getWindow();
        locked = want;
        haveMouse = false;
        InputConstants.grabOrReleaseMouse(w, want ? InputConstants.CURSOR_DISABLED : InputConstants.CURSOR_NORMAL,
                w.getScreenWidth() / 2.0, w.getScreenHeight() / 2.0);
        minecraft.mouseHandler.setIgnoreFirstMove();
    }

    private void reset() {
        keys = taps = 0;
        dx = dy = 0;
        lock(false);
    }

    void transmit(MirrorLink link) {
        if (!shown || !fresh() || !MirrorSession.hasRecentFrame(this) || serial <= 0 || !minecraft.isWindowActive() || minecraft.getOverlay() != null) {
            reset();
            return;
        }
        lock(true);
        if (link.sendInput(MirrorControls.encode(serial, keys, taps, dx, dy))) {
            taps = 0;
            dx = dy = 0;
        } else reset();
    }

    private void change(KeyMapping mapping, boolean down) {
        int bit = MirrorControls.binding(minecraft.options, mapping);
        if (bit >= MirrorControls.SLOT) {
            if (down) taps = (taps & MirrorControls.MASK) | bit;
        } else if (down) {
            if ((keys & bit) == 0) taps |= bit;
            keys |= bit;
        } else keys &= ~bit;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        if (MirrorSession.viewingScene() && minecraft.options.keyTogglePerspective.matches(event)) {
            minecraft.options.setCameraType(minecraft.options.getCameraType().cycle());
            return true;
        }
        if (locked) for (var k : bindings) if (k.matches(event)) change(k, true);
        return true;
    }

    @Override public boolean keyReleased(KeyEvent event) {
        if (locked) for (var k : bindings) if (k.matches(event)) change(k, false);
        return true;
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean dbl) {
        if (locked) for (var k : bindings) if (k.matchesMouse(event)) change(k, true);
        return true;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (locked) for (var k : bindings) if (k.matchesMouse(event)) change(k, false);
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (locked && vertical != 0) change(minecraft.options.keyHotbarSlots[
                Math.floorMod(slot - (int)Math.signum(vertical), 9)], true);
        return true;
    }

    @Override public void mouseMoved(double x, double y) {
        if (!locked) return;
        if (haveMouse) {
            var o = minecraft.options;
            double f = o.sensitivity().get() * .6 + .2;
            double speed = f * f * f * 8 * minecraft.getWindow().getGuiScale();
            dx += (x - lastX) * speed * (o.invertMouseX().get() ? -1 : 1);
            dy += (y - lastY) * speed * (o.invertMouseY().get() ? -1 : 1);
        }
        haveMouse = true;
        lastX = x;
        lastY = y;
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {}

    @Override public void render(GuiGraphics g, int x, int y, float tick) {
        boolean scene = MirrorSession.viewingScene();
        shown = reason == null && fresh() && (scene ? MirrorSession.hasRecentFrame(this) : MirrorSession.draw(this, g, width, height));
        int cx = width / 2, cy = height / 2;
        if (!shown) {
            g.fill(0, 0, width, height, 0xFF11141B);
            g.drawCenteredString(font, title, cx, cy - 18, 0xFFFFFFFF);
            String wait = scene && MirrorSession.connected()
                    ? text("ПК 2 підключено · чекаємо входу у світ", "ПК 2 подключён · ждём входа в мир", "PC 2 paired · waiting for world")
                    : MirrorSession.connected()
                    ? text("Чекаємо на гру першого ПК", "Ожидаем игру первого ПК", "Waiting for host gameplay")
                    : text("Підключення…", "Подключение…", "Connecting…");
            g.drawCenteredString(font, reason != null ? reason : wait, cx, cy, reason == null ? 0xFFADBBDC : 0xFFFFA28F);
        } else if (!scene) {
            g.nextStratum();
            g.fill(cx - 4, cy, cx + 5, cy + 1, 0xEFFFFFFF);
            g.fill(cx, cy - 4, cx + 1, cy + 5, 0xEFFFFFFF);
            g.drawCenteredString(font, "HP " + health + "   ·   " + (slot + 1) + "/9   ·   " +
                    text("Їжа ", "Еда ", "Food ") + food, cx, height - 15, 0xFFFFFFFF);
        }
        String label = locked ? text("Керування", "Управление", "Control") : text("Перегляд", "Просмотр", "Viewing");
        String info = (scene ? "LAN 3D" : "LAN") + "  ·  " + label + "  ·  Esc";
        int left = scene ? cx - font.width(info) / 2 : 7;
        int top = scene ? height - 66 : 6;
        if (scene) g.fill(left - 4, top - 3, left + font.width(info) + 4, top + 11, 0xBF10141E);
        g.drawString(font, info, left, top, locked ? 0xFF91FFC7 : 0xFFFFFFFF);
    }

    @Override public void removed() { reset(); MirrorSession.stop(); }
    @Override public void onClose() { minecraft.setScreen(back); }
}
