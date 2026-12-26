package com.dash.client.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;

final class VisualBindings {
    static boolean assign(Minecraft client, KeyMapping mapping, KeyEvent event) {
        return assign(client, mapping, InputConstants.getKey(event));
    }

    static boolean assign(Minecraft client, KeyMapping mapping, InputConstants.Key key) {
        if (InputConstants.UNKNOWN.equals(key) || hasConflict(client, mapping, key)) return false;
        setKey(client, mapping, key);
        return true;
    }

    static void unbind(Minecraft client, KeyMapping mapping) {
        setKey(client, mapping, InputConstants.UNKNOWN);
    }

    private static boolean hasConflict(Minecraft client, KeyMapping own, InputConstants.Key key) {
        for (KeyMapping mapping : client.options.keyMappings) {
            if (mapping != own && SaveMode.isManagedBinding(mapping) && !mapping.isUnbound()
                    && KeyBindingHelper.getBoundKeyOf(mapping).equals(key)) {
                return true;
            }
        }
        return false;
    }

    static boolean conflicts(Minecraft client, KeyMapping mapping) {
        return !mapping.isUnbound() && hasConflict(client, mapping, KeyBindingHelper.getBoundKeyOf(mapping));
    }

    private static void setKey(Minecraft client, KeyMapping mapping, InputConstants.Key key) {
        mapping.setKey(key);
        mapping.setDown(false);
        while (mapping.consumeClick()) {
            // A queued press belongs to the old key.
        }
        KeyMapping.resetMapping();
        client.options.save();
    }

    static Path configFile(String name) {
        return com.dash.client.client.DashConfigSession.root().resolve(name);
    }

    static Properties load(Path path) throws IOException {
        Properties properties = new Properties();
        if (Files.isRegularFile(path)) {
            try (var reader = Files.newBufferedReader(path)) {
                properties.load(reader);
            }
        }
        return properties;
    }

    static void save(Path path, Properties properties, String comment) throws IOException {
        if (!SaveMode.isPaused()) Files.createDirectories(path.getParent());
        DashConfigSession.checkWrite();
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                properties.store(writer, comment);
            }
            DashConfigSession.checkWrite();
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            DashConfigSession.discardTemporary(temporary);
        }
    }

}
