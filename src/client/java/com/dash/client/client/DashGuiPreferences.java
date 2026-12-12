package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

/** Small GUI-only preferences. Gameplay modules and the HUD configuration are independent. */
final class DashGuiPreferences {
    static final int COMPACT = 0;
    static final int COMFORTABLE = 1;
    private static final long MAX_FILE_BYTES = 8 * 1024;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile boolean loaded;
    private static volatile int previewLayout = COMPACT;
    private static volatile boolean accentControls = true;
    private static volatile boolean accentBorders = true;
    private static volatile boolean accentText;

    private DashGuiPreferences() {}

    static int previewLayout() { load(); return previewLayout; }
    static boolean accentControls() { load(); return accentControls; }
    static boolean accentBorders() { load(); return accentBorders; }
    static boolean accentText() { load(); return accentText; }

    static void load() {
        if (loaded) return;
        synchronized (DashGuiPreferences.class) {
            if (loaded) return;
            Path file = file();
            try {
                if (Files.isRegularFile(file)) {
                    if (Files.size(file) > MAX_FILE_BYTES) {
                        LOGGER.warn("Ignoring oversized Dash ClickGUI preferences: {}", file);
                    } else {
                        Properties properties = new Properties();
                        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                            properties.load(reader);
                        }
                        String layout = properties.getProperty("previewLayout", "0");
                        if (layout.equals("0") || layout.equals("1")) previewLayout = Integer.parseInt(layout);
                        else LOGGER.warn("Ignoring invalid Dash ClickGUI previewLayout");
                        accentControls = readBoolean(properties, "accentControls", true);
                        accentBorders = readBoolean(properties, "accentBorders", true);
                        accentText = readBoolean(properties, "accentText", false);
                    }
                }
            } catch (IOException | IllegalArgumentException problem) {
                LOGGER.warn("Could not read Dash ClickGUI preferences", problem);
            } finally {
                loaded = true;
            }
        }
    }

    static synchronized boolean setPreviewLayout(int layout) {
        if (layout != COMPACT && layout != COMFORTABLE) throw new IllegalArgumentException("Unknown preview layout");
        load();
        int previous = previewLayout;
        if (previous == layout) return true;
        previewLayout = layout;
        if (save()) return true;
        previewLayout = previous;
        return false;
    }

    /** 0 = controls, 1 = borders, 2 = text. */
    static synchronized boolean toggleAccent(int group) {
        if (group < 0 || group > 2) throw new IllegalArgumentException("Unknown accent application group");
        load();
        boolean controls = accentControls, borders = accentBorders, text = accentText;
        switch (group) {
            case 0 -> accentControls = !accentControls;
            case 1 -> accentBorders = !accentBorders;
            case 2 -> accentText = !accentText;
            default -> throw new AssertionError(group);
        }
        if (save()) return true;
        accentControls = controls;
        accentBorders = borders;
        accentText = text;
        return false;
    }

    static synchronized boolean reset() {
        load();
        int oldLayout = previewLayout;
        boolean controls = accentControls, borders = accentBorders, text = accentText;
        previewLayout = COMPACT;
        accentControls = accentBorders = true;
        accentText = false;
        if (save()) return true;
        previewLayout = oldLayout;
        accentControls = controls;
        accentBorders = borders;
        accentText = text;
        return false;
    }

    static synchronized boolean save() {
        load();
        Path destination = file();
        Path temporary = null;
        try {
            Files.createDirectories(destination.getParent());
            temporary = Files.createTempFile(destination.getParent(), "dash-clickgui-", ".tmp");
            Properties properties = new Properties();
            properties.setProperty("previewLayout", Integer.toString(previewLayout));
            properties.setProperty("accentControls", Boolean.toString(accentControls));
            properties.setProperty("accentBorders", Boolean.toString(accentBorders));
            properties.setProperty("accentText", Boolean.toString(accentText));
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Dash ClickGUI preferences");
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException problem) {
            LOGGER.warn("Could not save Dash ClickGUI preferences", problem);
            return false;
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException problem) { LOGGER.warn("Could not remove temporary ClickGUI preferences", problem); }
            }
        }
    }

    private static boolean readBoolean(Properties properties, String key, boolean fallback) {
        String value = properties.getProperty(key);
        if (value == null) return fallback;
        if (value.equalsIgnoreCase("true")) return true;
        if (value.equalsIgnoreCase("false")) return false;
        LOGGER.warn("Ignoring invalid Dash ClickGUI {}", key);
        return fallback;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-clickgui.properties");
    }
}
