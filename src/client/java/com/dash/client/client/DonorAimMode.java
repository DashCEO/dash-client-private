package com.dash.client.client;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

abstract class DonorAimMode {
    abstract double speed();
    abstract void acquired();
    abstract void reset();
    abstract double[] offset(Entity target);
    abstract double heightOffset();
    abstract void advance(double frameScale, long nowMillis, Entity target);
    abstract double[] step(double yawError, long acquiredAt, double previousYaw, double pitchError,
                           double distance, double previousPitch, double speed, long nowMillis,
                           Player player, double frameScale);
}
