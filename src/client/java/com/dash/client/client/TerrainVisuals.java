package com.dash.client.client;

import net.minecraft.client.Minecraft;

final class TerrainVisuals {
    private static volatile boolean grassTint;

    private TerrainVisuals() {}

    static void refresh(Minecraft client) {
        boolean active = CosmicSky.isActive(client.level);
        if (active == grassTint) return;
        grassTint = active;
        if (client.level != null) client.levelRenderer.allChanged();
    }

    static boolean isGrassTintActive() { return !SaveMode.isPaused() && grassTint; }
}
