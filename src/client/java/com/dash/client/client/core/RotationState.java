package com.dash.client.client.core;

import com.dash.client.client.core.DashRotationController.Owner;

/** Tick budget belongs to the client tick, never to a module or a target. */
final class RotationState {
    private boolean open;
    private boolean manual;
    private boolean pendingInput;
    private boolean committed;
    private Owner selected;

    void begin() {
        open = true;
        manual = pendingInput;
        pendingInput = false;
        committed = false;
        selected = null;
    }

    void select(boolean trigger, boolean aura, boolean assist) {
        if (open && !committed) {
            selected = trigger ? Owner.TRIGGER_BOT : aura ? Owner.KILL_AURA : assist ? Owner.AIM_ASSIST : null;
        }
    }

    void manualInput() {
        if (open) manual = true;
        else pendingInput = true;
    }

    boolean manual() { return manual || pendingInput; }
    int applications() { return committed ? 1 : 0; }

    boolean accepts(Owner owner) {
        return open && !manual && !committed && owner != null && selected == owner;
    }

    boolean commit(Owner owner) {
        if (!accepts(owner)) return false;
        committed = true;
        return true;
    }

    void end() {
        open = false;
        selected = null;
    }

    void disconnect() {
        end();
        manual = pendingInput = committed = false;
    }
}
