package com.dash.client.client;

import com.dash.client.DashClient;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Property adapter for the three imported item modules. Profiles own the module toggle separately. */
final class ItemModuleValues {
    private final String prefix;
    private final String filename;
    private final Runnable reset;
    private final Properties data = new Properties();

    ItemModuleValues(String prefix, String filename, Runnable reset) {
        this.prefix = prefix + ".";
        this.filename = filename;
        this.reset = reset;
    }

    private Path file() { return FabricLoader.getInstance().getConfigDir().resolve(filename); }

    void load() {
        try {
            data.putAll(InventoryBindSupport.load(file()));
        } catch (IOException | IllegalArgumentException e) {
            DashClient.LOGGER.warn("Could not read {}", filename, e);
        }
    }

    void fallback(String key, Object value) { data.putIfAbsent(key, String.valueOf(value)); }
    boolean enabled() { return flag("enabled", false); }
    boolean active() { return enabled() && !SaveMode.isPaused(); }

    boolean flag(String key, boolean fallback) {
        String value = data.getProperty(key);
        return "true".equals(value) || (!"false".equals(value) && fallback);
    }

    int integer(String key, int fallback) {
        try {
            return Integer.parseInt(data.getProperty(key));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    double number(String key, double fallback, double min, double max) {
        try {
            double value = Double.parseDouble(data.getProperty(key, ""));
            return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    void capture(Properties profile) {
        for (String key : data.stringPropertyNames()) {
            if (!key.equals("enabled")) profile.setProperty(prefix + key, data.getProperty(key));
        }
    }

    boolean apply(Properties profile) {
        Properties next = new Properties();
        next.putAll(data);
        for (String key : profile.stringPropertyNames()) {
            if (key.startsWith(prefix) && !key.equals(prefix + "enabled") && data.containsKey(key.substring(prefix.length()))) {
                next.setProperty(key.substring(prefix.length()), profile.getProperty(key));
            }
        }
        return save(next);
    }

    boolean set(String key, Object value) {
        Properties next = new Properties();
        next.putAll(data);
        next.setProperty(key, String.valueOf(value));
        return save(next);
    }

    private boolean save(Properties next) {
        if (SaveMode.isPaused()) return false;
        if (data.equals(next)) return true;
        try {
            InventoryBindSupport.save(file(), next, "Dash Client " + prefix);
            data.clear();
            data.putAll(next);
            reset.run();
            return true;
        } catch (IOException e) {
            DashClient.LOGGER.warn("Could not save {}", filename, e);
            return false;
        }
    }

    DashModuleSettings.Control toggle(String key, String name, String hint, boolean fallback) {
        return DashModuleSettings.toggle(prefix + key, name, hint, () -> flag(key, fallback), value -> set(key, value));
    }

    DashModuleSettings.Control color(String key, String name, String hint, int fallback) {
        return new DashModuleSettings.Control(prefix + key, DashModuleSettings.Kind.COLOR, name, hint,
            () -> integer(key, fallback) | 0xff000000, value -> set(key, value), List.of(), 0, 0, 0);
    }

    DashModuleSettings.Control selection(String key, String name, String hint, List<String> options, int fallback) {
        int all = (1 << options.size()) - 1;
        return new DashModuleSettings.Control(prefix + key, DashModuleSettings.Kind.MULTISELECT, name, hint,
            () -> integer(key, fallback) & all, value -> set(key, value), options, 0, all, 1);
    }
}
