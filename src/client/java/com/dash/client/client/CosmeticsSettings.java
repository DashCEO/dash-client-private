package com.dash.client.client;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

final class CosmeticsSettings {
    private static final Logger LOGGER = LoggerFactory.getLogger("Dash Cosmetics");

    private static boolean wings;
    private static boolean gothSkin;

    private CosmeticsSettings() {
    }

    static void load() {
        Path file = file();
        if (!Files.isRegularFile(file)) {
            return;
        }
        Properties properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
            wings = Boolean.parseBoolean(properties.getProperty("wings", "false"));
            gothSkin = Boolean.parseBoolean(properties.getProperty("gothSkin", "false"));
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("Could not read Dash cosmetics settings", exception);
        }
    }

    static boolean wings() {
        return wings;
    }

    static boolean gothSkin() {
        return gothSkin;
    }

    static void toggleWings() {
        wings = !wings;
        save();
    }

    static void toggleGothSkin() {
        gothSkin = !gothSkin;
        save();
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dash-cosmetics.properties");
    }

    private static void save() {
        Properties properties = new Properties();
        properties.setProperty("wings", Boolean.toString(wings));
        properties.setProperty("gothSkin", Boolean.toString(gothSkin));
        Path file = file();
        Path temporary = null;
        try {
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), "dash-cosmetics-", ".tmp");
            try (var output = Files.newOutputStream(temporary)) {
                properties.store(output, "Dash cosmetics");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            LOGGER.warn("Could not save Dash cosmetics settings", exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.warn("Could not remove temporary cosmetics settings", exception);
                }
            }
        }
    }
}
