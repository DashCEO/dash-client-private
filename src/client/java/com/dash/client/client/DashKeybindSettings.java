package com.dash.client.client;

import java.util.Arrays;
import net.minecraft.client.KeyMapping;

/** The controls screen shows only bindings that can be used in the current Dash state. */
public final class DashKeybindSettings {
    private static KeyMapping[] cachedSource;
    private static KeyMapping[] cachedPausedView;

    private DashKeybindSettings() {}

    public static KeyMapping[] visibleBindings(KeyMapping[] bindings) {
        if (!SaveMode.isPaused()) return bindings;
        if (cachedSource != bindings) {
            cachedPausedView = Arrays.stream(bindings)
                    .filter(binding -> !SaveMode.isManagedBinding(binding))
                    .toArray(KeyMapping[]::new);
            cachedSource = bindings;
        }
        return cachedPausedView;
    }
}
