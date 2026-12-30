package com.dash.client.client;

import static com.dash.client.client.MirrorControls.*;

import java.nio.ByteBuffer;
import net.minecraft.world.entity.player.Input;

/** Deterministic controls checks. No client, network connection or wall clock needed. */
public final class MirrorControlsChecks {
    private static final long TICK = 50_000_000L;
    private static final Input LOCAL = new Input(false, true, false, true, false, true, false);
    private static final Input NEUTRAL = new Input(false, false, false, false, false, false, false);

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static byte[] input(int serial, int held, int taps) {
        return MirrorControls.encode(serial, held, taps, 0, 0);
    }

    private static MirrorControls active() {
        var state = new MirrorControls();
        require(!state.granted() && state.serial() == 0 && state.movement(LOCAL) == LOCAL, "initial local control");
        require(!state.apply(null, input(1, JUMP, ATTACK), 0), "viewer starts read-only");
        state.grant(true, 0);
        require(state.granted() && state.serial() == 0, "grant waits for fresh tick");
        require(!state.apply(null, input(0, JUMP, ATTACK), 0), "no zero serial");
        state.advance(TICK);
        require(state.serial() == 1, "first active tick");
        return state;
    }

    private static void grants() {
        var state = active();
        int first = state.serial();
        byte[] previous = input(first, FORWARD, ATTACK | SLOT);
        require(state.apply(null, previous, TICK), "initial authorized action");
        state.grant(false, TICK);
        require(!state.granted() && state.serial() == 0 && !state.apply(null, previous, TICK), "revoked");
        require(!state.down(FORWARD) && !state.click(ATTACK) && !state.click(SLOT), "revoked keys");
        require(state.movement(LOCAL) == LOCAL, "return local movement");
        state.grant(true, TICK);
        require(!state.apply(null, previous, TICK), "no replay during regrant");
        state.advance(2 * TICK);
        require(!state.apply(null, previous, 2 * TICK), "previous grant cannot control new session");
        int fresh = state.serial();
        require(fresh > first && state.movement(LOCAL).equals(NEUTRAL), "fresh state");
        require(!state.apply(null, input(fresh + 1, BACK, USE), 2 * TICK), "future serial");
        require(state.apply(null, input(fresh, LEFT, 0), 2 * TICK), "new grant");
        for (int i = 1; i <= 6; i++) state.advance((2 + i) * TICK);
        require(state.apply(null, input(fresh, LEFT, 0), 8 * TICK), "six-tick lag accepted");
        state.advance(9 * TICK);
        require(!state.apply(null, input(fresh, RIGHT, ATTACK), 9 * TICK), "older than six ticks rejected");
        require(state.down(LEFT) && !state.down(RIGHT) && !state.click(ATTACK), "stale packet changed state");
    }

    private static void movement() {
        var state = active();
        for (int mask = 0; mask < 128; mask++) {
            require(state.apply(null, input(state.serial(), mask, 0), TICK), "keys accepted");
            Input expected = new Input((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0,
                    (mask & 8) != 0, (mask & 16) != 0, (mask & 32) != 0, (mask & 64) != 0);
            require(expected.equals(state.movement(LOCAL)), "movement bit mapping " + mask);
            require(!state.click(ATTACK) && !state.click(USE) && !state.down(SLOT), "movement isolation");
        }
        require(state.apply(null, input(state.serial(), 0, 0), TICK), "release");
        require(state.movement(LOCAL).equals(NEUTRAL), "release restores neutral");
    }

    private static void clicks() {
        var state = active();
        int echo = state.serial();
        require(state.apply(null, input(echo, ATTACK | USE, 0), TICK), "held buttons");
        require(state.down(ATTACK) && state.down(USE) && !state.click(ATTACK) && !state.click(USE),
                "held buttons do not synthesize clicks");
        require(state.apply(null, input(echo, 0, 2 * SLOT | ATTACK), TICK), "attack press");
        require(state.apply(null, input(echo, 0, 9 * SLOT | USE), TICK), "use press");
        require(!state.click(0) && !state.click(FORWARD) && !state.click(2 * SLOT), "wrong binding");
        for (int action : new int[]{ATTACK, USE, 9 * SLOT}) {
            require(state.click(action) && !state.click(action), "edge consumed once " + action);
        }
        state.advance(2 * TICK);
        require(state.apply(null, input(state.serial(), 0, SLOT | ATTACK | USE), 2 * TICK), "next press");
        require(state.click(ATTACK) && !state.click(ATTACK), "separate press on next tick");
        state.advance(3 * TICK);
        require(!state.click(SLOT) && !state.click(USE), "unread edges do not replay");
    }

    private static void malformedAndIdle() {
        var state = active();
        require(state.apply(null, input(state.serial(), JUMP | SHIFT, 0), TICK), "hold");
        byte[] invalidX = input(state.serial(), 0, USE);
        byte[] invalidY = input(state.serial(), 0, ATTACK);
        ByteBuffer.wrap(invalidX).putShort(8, (short)19201);
        ByteBuffer.wrap(invalidY).putShort(10, Short.MIN_VALUE);
        for (byte[] bad : new byte[][]{new byte[0], new byte[11], new byte[13], invalidX, invalidY,
                input(-1, 0, ATTACK), input(state.serial(), SLOT, 0), input(state.serial(), 0, SLOT * 10),
                input(state.serial(), 0xFFFF, 0xFFFF)}) {
            require(!state.apply(null, bad, 5 * TICK), "malformed payload accepted");
            require(state.down(JUMP) && state.down(SHIFT) && !state.click(ATTACK) && !state.click(USE),
                    "malformed payload changed controls");
        }
        state.advance(TICK + 300_000_001L);
        require(state.granted() && state.movement(LOCAL).equals(NEUTRAL), "idle clears keys before reclaim");
        state.advance(TICK + 1_500_000_001L);
        require(!state.granted() && state.serial() == 0 && state.movement(LOCAL) == LOCAL, "idle hands back control");
        var bytes = ByteBuffer.wrap(MirrorControls.encode(42, FORWARD, USE, 2500, -2500));
        require(bytes.remaining() == 12 && bytes.getInt() == 42 && bytes.getShort() == FORWARD
                && bytes.getShort() == USE && bytes.getShort() == 19200 && bytes.getShort() == -19200,
                "fixed input layout and bounded camera deltas");
    }

    public static void main(String[] args) {
        grants();
        movement();
        clicks();
        malformedAndIdle();
        var state = active();
        require(state.apply(null, input(state.serial(), 0, JUMP), TICK) && state.down(JUMP), "one-tick tap");
        state.advance(2 * TICK);
        require(!state.down(JUMP), "tap release without repeat");
        require(state.apply(null, input(state.serial(), LEFT, 0), 2 * TICK), "fresh input");
        require(!state.apply(null, input(1, RIGHT, 0), 2 * TICK) && state.down(LEFT), "no delayed replay");
        System.out.println("PASS MirrorControls grants, stale input, 128 movement masks, clicks, slots, validation and idle");
    }
}
