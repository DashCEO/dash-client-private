package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.util.Util;

/** Serializes snapshots via the same atomic writer used by inventory bindings. */
final class ActionOptions {
    private final String filename;
    private final Consumer<Properties> capture;
    private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);
    private Path path;

    ActionOptions(String filename, Consumer<Properties> capture) {
        this.filename = filename;
        this.capture = capture;
    }

    boolean register(Predicate<Properties> restore) {
        if (path != null) return false;
        Path file = InventoryBindSupport.configFile(filename);
        try {
            Properties values = InventoryBindSupport.load(file);
            if (!values.isEmpty() && !restore.test(values)) LogUtils.getLogger().warn("Invalid options in {}", filename);
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Cannot read {}", filename, error);
        }
        path = file;
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> writes.join());
        return true;
    }

    boolean save() {
        if (path == null) return true; // Startup read, before registration has completed.
        if (SaveMode.isPaused()) return false;
        Properties values = new Properties();
        capture.accept(values);
        writes = writes.thenRunAsync(() -> {
            try {
                InventoryBindSupport.save(path, values, "Dash Client");
            } catch (IOException error) {
                LogUtils.getLogger().warn("Cannot save {}", filename, error);
            }
        }, Util.ioPool()).exceptionally(error -> {
            LogUtils.getLogger().warn("Cannot save {}", filename, error);
            return null;
        });
        return true;
    }

    static boolean flag(Properties p, String key, boolean fallback) {
        String value = p.getProperty(key);
        if (value == null) return fallback;
        if (value.equalsIgnoreCase("true")) return true;
        if (value.equalsIgnoreCase("false")) return false;
        throw new IllegalArgumentException(key);
    }

    static float number(Properties p, String key, float fallback, float min, float max) {
        float value = Float.parseFloat(p.getProperty(key, Float.toString(fallback)));
        if (!(value >= min && value <= max)) throw new IllegalArgumentException(key);
        return value;
    }
}
