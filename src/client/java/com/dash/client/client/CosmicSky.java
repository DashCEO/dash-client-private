package com.dash.client.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.ARGB;

public final class CosmicSky {
    private static final int GRASS_SHADE = 0xFF26243D;

    private CosmicSky() {}

    public static boolean isEnabled() {
        return Atmosphere.isModeEnabled(Atmosphere.Mode.COSMIC_SKY);
    }

    public static void toggle() {
        Atmosphere.toggleMode(Atmosphere.Mode.COSMIC_SKY);
    }

    public static boolean isActive(ClientLevel level) {
        return Atmosphere.activeMode(level) == Atmosphere.Mode.COSMIC_SKY;
    }

    public static int grassColor(int original) {
        if (!TerrainVisuals.isGrassTintActive()) {
            return original;
        }
        return ARGB.srgbLerp(0.55F, original | 0xFF000000, GRASS_SHADE) & 0xFFFFFF;
    }

}
