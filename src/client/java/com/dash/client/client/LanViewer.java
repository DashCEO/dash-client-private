package com.dash.client.client;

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
abstract class LanViewer extends Screen {
    private final Screen back;
    private int serial, keys, taps, slot;
    int health, food;
    private boolean visible, shown, locked, grabbed, haveMouse;
    boolean settings;
    private final java.util.Set<Integer> pressedKeys = new java.util.HashSet<>();
    private double lastX, lastY, dx, dy;
    private long statusAt;
    String reason;
    private KeyMapping[] bindings;

    LanViewer(Screen back) {
        super(Component.literal("Double Session · LAN"));
        this.back = back;
    }

    @Override protected void init() {
        settings = false;
        var o = minecraft.options;
        bindings = new KeyMapping[] {o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keyShift,
                o.keySprint, o.keyUse, o.keyAttack, o.keyHotbarSlots[0], o.keyHotbarSlots[1], o.keyHotbarSlots[2],
                o.keyHotbarSlots[3], o.keyHotbarSlots[4], o.keyHotbarSlots[5], o.keyHotbarSlots[6],
                o.keyHotbarSlots[7], o.keyHotbarSlots[8]};
        resetLocal();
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

    int slotNumber() { return slot; }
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
    boolean inSettings() { return settings; }
    boolean held(KeyMapping key) {
        return locked && (keys & MirrorControls.binding(minecraft.options, key)) != 0;
    }
    abstract boolean recent();
    abstract boolean isScene();
    abstract String waitLabel();
    abstract String barLabel(boolean control);
    abstract void endView();
    boolean beginLocal(KeyEvent event) { return false; }
    boolean localAction(KeyEvent event, boolean pressed) { return false; }
    boolean localTurn(double x, double y) { return false; }
    boolean localScroll(double amount) { return false; }
    boolean looking() { return false; }
    void releaseLocal() {}
    void drawVideoHud(GuiGraphics graphics) {}
    boolean drawVideo(GuiGraphics graphics) { return false; }

    private boolean fresh() {
        long now = System.nanoTime();
        return visible && now - statusAt < 400_000_000L;
    }

    private void grab(boolean want) {
        if (grabbed == want) return;
        var w = minecraft.getWindow();
        grabbed = want;
        haveMouse = false;
        InputConstants.grabOrReleaseMouse(w, want ? InputConstants.CURSOR_DISABLED : InputConstants.CURSOR_NORMAL,
                w.getScreenWidth() / 2.0, w.getScreenHeight() / 2.0);
        minecraft.mouseHandler.setIgnoreFirstMove();
    }

    final void reset() {
        keys = taps = 0;
        dx = dy = 0;
        locked = false;
        grab(false);
    }

    void resetLocal() {
        pressedKeys.clear();
        releaseLocal();
        reset();
    }

    void neutral(MirrorLink link) {
        if (serial > 0 && fresh()) link.sendInput(MirrorControls.encode(serial, 0, 0, 0, 0));
    }

    void transmit(MirrorLink link) {
        if (!shown || !fresh() || !recent() || !minecraft.isWindowActive() || minecraft.getOverlay() != null) {
            resetLocal();
            return;
        }
        if (serial <= 0) {
            keys = taps = 0;
            dx = dy = 0;
            locked = false;
            grab(looking());
            return;
        }
        locked = true;
        grab(true);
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
        if (isScene() && recent() && minecraft.isWindowActive()) {
            if (!pressedKeys.add(event.key())) return true;
            if (beginLocal(event)) return true;
            if (minecraft.options.keyTogglePerspective.matches(event)) {
                minecraft.options.setCameraType(minecraft.options.getCameraType().cycle());
                return true;
            }
            if (localAction(event, true)) return true;
        }
        if (locked) for (var k : bindings) if (k.matches(event)) change(k, true);
        return true;
    }

    @Override public boolean keyReleased(KeyEvent event) {
        pressedKeys.remove(event.key());
        if (isScene()) localAction(event, false);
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
        if (localScroll(vertical)) return true;
        if (locked && vertical != 0) change(minecraft.options.keyHotbarSlots[
                Math.floorMod(slot - (int)Math.signum(vertical), 9)], true);
        return true;
    }

    @Override public void mouseMoved(double x, double y) {
        if (!grabbed) return;
        if (haveMouse) {
            var o = minecraft.options;
            double f = o.sensitivity().get() * .6 + .2;
            double speed = f * f * f * 8 * minecraft.getWindow().getGuiScale();
            double mx = (x - lastX) * speed * (o.invertMouseX().get() ? -1 : 1);
            double my = (y - lastY) * speed * (o.invertMouseY().get() ? -1 : 1);
            if (!localTurn(mx, my) && locked) {
                dx += mx;
                dy += my;
            }
        }
        haveMouse = true;
        lastX = x;
        lastY = y;
    }


    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {}

    @Override public void render(GuiGraphics g, int x, int y, float tick) {
        boolean scene = isScene();
        shown = reason == null && fresh() && (scene ? recent() : drawVideo(g));
        int cx = width / 2, cy = height / 2;
        if (!shown) {
            g.fill(0, 0, width, height, 0xFF11141B);
            g.drawCenteredString(font, title, cx, cy - 18, 0xFFFFFFFF);
            g.drawCenteredString(font, reason != null ? reason : waitLabel(), cx, cy,
                    reason == null ? 0xFFADBBDC : 0xFFFFA28F);
        } else if (!scene) drawVideoHud(g);
        String info = font.plainSubstrByWidth((scene ? "LAN 3D" : "LAN") + "  ·  " + barLabel(locked) + "  ·  Esc", width - 14);
        int left = scene ? cx - font.width(info) / 2 : 7;
        int top = scene ? Math.max(6, height - 84) : 6;
        if (scene) g.fill(left - 4, top - 3, left + font.width(info) + 4, top + 11, 0xBF10141E);
        g.drawString(font, info, left, top, locked ? 0xFF91FFC7 : 0xFFFFFFFF);
    }

    @Override public void removed() { resetLocal(); if (!settings) endView(); }
    @Override public void onClose() { minecraft.setScreen(back); }
}
