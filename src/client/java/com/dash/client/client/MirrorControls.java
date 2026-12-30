package com.dash.client.client;

import java.nio.ByteBuffer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.world.entity.player.Input;

/** A whitelist of game actions, never key codes, chat, inventory operations or Minecraft packets. */
final class MirrorControls {
    static final int FORWARD = 1, BACK = 2, LEFT = 4, RIGHT = 8, JUMP = 16, SHIFT = 32, SPRINT = 64;
    static final int ATTACK = 128, USE = 256, SLOT = 512, MASK = 511;
    private static final long IDLE = 300_000_000L;
    private int tick, firstAllowed, latest, held, tapped, clicks, slot;
    private long last;
    private boolean allowed;

    static int binding(Options o, KeyMapping k) {
        if (k == o.keyUp) return FORWARD;
        if (k == o.keyDown) return BACK;
        if (k == o.keyLeft) return LEFT;
        if (k == o.keyRight) return RIGHT;
        if (k == o.keyJump) return JUMP;
        if (k == o.keyShift) return SHIFT;
        if (k == o.keySprint) return SPRINT;
        if (k == o.keyAttack) return ATTACK;
        if (k == o.keyUse) return USE;
        for (int i = 0; i < 9; i++) if (k == o.keyHotbarSlots[i]) return SLOT * (i + 1);
        return 0;
    }

    static byte[] encode(int serial, int keys, int taps, double x, double y) {
        return ByteBuffer.allocate(12).putInt(serial).putShort((short)keys).putShort((short)taps)
                .putShort(turn(x)).putShort(turn(y)).array();
    }

    private static short turn(double amount) {
        return (short)Math.clamp(Math.round(amount * 16), -19200, 19200);
    }

    void grant(boolean enable, long now) {
        allowed = enable;
        firstAllowed = tick + 1;
        latest = 0;
        last = now;
        clear();
    }

    private void clear() { held = tapped = clicks = slot = 0; }
    boolean granted() { return allowed; }
    int serial() { return allowed && tick >= firstAllowed ? tick : 0; }

    void advance(long now) {
        tapped = clicks = slot = 0;
        if (++tick <= 0) { tick = 1; grant(false, now); }
        if (now - last > IDLE) clear();
        if (now - last > 1_500_000_000L) grant(false, now);
    }

    // Echoing a recent host tick also bounds delayed TCP data without comparing two PC clocks.
    boolean apply(Minecraft mc, byte[] payload, long now) {
        if (!allowed || payload == null || payload.length != 12) return false;
        var b = ByteBuffer.wrap(payload);
        int echo = b.getInt(), keys = Short.toUnsignedInt(b.getShort()), taps = Short.toUnsignedInt(b.getShort());
        int dx = b.getShort(), dy = b.getShort();
        if (echo < firstAllowed || echo < latest || echo > tick || tick - echo > 6 || keys > MASK || taps / SLOT > 9
                || Math.abs(dx) > 19200 || Math.abs(dy) > 19200) return false;
        last = now;
        latest = echo;
        held = keys;
        tapped |= taps & MASK;
        clicks |= taps & (ATTACK | USE);
        if (taps >= SLOT) slot = (taps / SLOT) * SLOT;
        if (dx != 0 || dy != 0) mc.player.turn(dx / 16.0, dy / 16.0);
        return true;
    }

    Input movement(Input original) {
        if (!allowed) return original;
        return new Input(down(FORWARD), down(BACK), down(LEFT), down(RIGHT), down(JUMP), down(SHIFT), down(SPRINT));
    }

    boolean down(int action) { return allowed && action < SLOT && ((held | tapped) & action) != 0; }
    boolean click(int action) {
        if (!allowed || action == 0) return false;
        if (action >= SLOT && action == slot) { slot = 0; return true; }
        if ((clicks & action) == 0) return false;
        clicks &= ~action;
        return true;
    }
}
