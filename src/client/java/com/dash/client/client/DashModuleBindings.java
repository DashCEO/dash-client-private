package com.dash.client.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Optional module shortcuts for the ClickGUI. Native module keys retain their existing behavior;
 * otherwise an unbound key uses the client's existing edge-triggered input dispatcher.
 */
final class DashModuleBindings {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, KeyMapping> BY_MODULE = new LinkedHashMap<>();
    private static boolean registered;

    private DashModuleBindings() {}

    /** Call once during client initialization, after native module key registrations. */
    static void register() {
        if (registered) return;
        registered = true;
        for (var module : DashClientClient.dashboardModules()) {
            String id = module.id();
            if (BY_MODULE.containsKey(id)) continue;
            if (id.equals("Freelook") || id.equals("Zoom")) {
                String held = "key.dash-visuals." + id.toLowerCase(Locale.ROOT);
                BY_MODULE.put(id, java.util.Objects.requireNonNull(KeyMapping.get(held), held));
                continue;
            }
            String name = "key.dash-visuals.module." + id.toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
            KeyMapping key = KeyMapping.get(name);
            if (key == null) {
                key = KeyBindingHelper.registerKeyBinding(new KeyMapping(name,
                        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, KeyMapping.Category.MISC));
            }
            BY_MODULE.put(id, key);
            DashBindInput.register(key, client -> {
                if (SaveMode.isPaused()) return false;
                try {
                    module.toggle().run();
                    return true;
                } catch (RuntimeException failure) {
                    LOGGER.error("Could not activate Dash module {} from its keybind", id, failure);
                    return false;
                }
            });
        }
    }

    static KeyMapping bindingFor(DashClientClient.DashboardModule module) {
        return module == null ? null : bindingFor(module.id());
    }

    static KeyMapping bindingFor(String moduleId) {
        return BY_MODULE.get(moduleId);
    }
}
