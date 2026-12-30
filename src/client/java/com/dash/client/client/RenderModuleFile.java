package com.dash.client.client;

import com.dash.client.DashClient;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Small adapter for the imported renderers. All writes still pass through DashConfigSession. */
record RenderModuleFile(String name) {
    private Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-" + name + ".properties");
    }

    Properties load() {
        try {
            return InventoryBindSupport.load(file());
        } catch (IOException | IllegalArgumentException error) {
            DashClient.LOGGER.warn("Could not read {} settings", name, error);
            return new Properties();
        }
    }

    boolean save(boolean enabled, Properties values) {
        if (SaveMode.isPaused()) return false;
        values.setProperty("enabled", Boolean.toString(enabled));
        try {
            InventoryBindSupport.save(file(), values, "Dash Client " + name);
            return true;
        } catch (IOException error) {
            DashClient.LOGGER.warn("Could not save {} settings", name, error);
            return false;
        }
    }

    boolean save(boolean enabled) {
        return save(enabled, new Properties());
    }

    static boolean flag(Properties values, String key) {
        String value = values.getProperty(key);
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IllegalArgumentException("Invalid switch " + key);
    }

    static double number(Properties values, String key, double min, double max) {
        double value = Double.parseDouble(values.getProperty(key));
        if (!Double.isFinite(value) || value < min - 1e-6 || value > max + 1e-6)
            throw new IllegalArgumentException("Invalid value for " + key);
        return Math.clamp(value, min, max);
    }

    static int choice(Properties values, String key, int count) {
        int value = Integer.parseInt(values.getProperty(key));
        if (value < 0 || value >= count) throw new IllegalArgumentException("Invalid selection " + key);
        return value;
    }
}
