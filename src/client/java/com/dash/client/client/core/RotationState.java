package com.dash.client.client.core;

import com.dash.client.client.core.DashRotationController.Owner;

/** Tick budget belongs to the client tick, never to a module or a target. */
final class RotationState {
    private boolean open;
    private boolean manual;
    private boolean pendingInput;
    private boolean committed;
    private Owner selected;
    private Owner movingOwner;
    private float movementYaw;
    private boolean trackedMovement;

    void begin() {
        open = true;
        manual = pendingInput;
        pendingInput = false;
        committed = false;
        selected = null;
        trackedMovement = false;
    }

    void select(boolean trigger, boolean aura, boolean assist) {
        if (open && !committed) {
            selected = trigger ? Owner.TRIGGER_BOT : aura ? Owner.KILL_AURA : assist ? Owner.AIM_ASSIST : null;
        }
    }

    void manualInput() {
        movingOwner = null;
        if (open) manual = true;
        else pendingInput = true;
    }

    // A change of target must not grant a new turn budget while a movement key is held.
    float movementHeading(float yaw, boolean moving) {
        trackedMovement = true;
        if (!moving || movingOwner != selected) movementYaw = yaw;
        movingOwner = moving ? selected : null;
        return movementYaw;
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
        if (!trackedMovement) movingOwner = null;
        open = false;
        selected = null;
    }

    void disconnect() {
        end();
        movingOwner = null;
        manual = pendingInput = committed = false;
    }
}
