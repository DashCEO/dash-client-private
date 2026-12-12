package com.dash.client.client;

import net.minecraft.client.Minecraft;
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

    static double mouseStep() {
        double sensitivity = Minecraft.getInstance().options.sensitivity().get();
        double value = sensitivity * .6 + .2;
        return value * value * value * 1.2;
    }

    static double quantize(double quantum, double value) {
        return quantum <= 1.0E-4 ? value : value - value % quantum;
    }
}