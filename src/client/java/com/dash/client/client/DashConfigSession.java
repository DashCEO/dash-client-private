package com.dash.client.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import net.fabricmc.loader.api.FabricLoader;

/** Fabric's getConfigDir() can create directories. Never call it to probe a paused session. */
public final class DashConfigSession {
    private record Directory(Path path, Object key, FileTime created) {
        static Directory read(Path path) throws IOException {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink()) throw new IOException("Not a config directory");
            return new Directory(path, attrs.fileKey(), attrs.creationTime());
        }
    }

    private static volatile Directory original;

    private DashConfigSession() {}

    public static Path root() {
        Path root = FabricLoader.getInstance().getConfigDir().resolve("dash-visuals");
        try {
            Files.createDirectories(root);
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unsafe visuals folder");
            return root;
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    static void capture() {
        try {
            capture(root());
        } catch (RuntimeException unavailable) {
            original = null;
            LogUtils.getLogger().warn("Config root unavailable during startup", unavailable);
        }
    }

    static void capture(Path config) {
        try {
            original = Directory.read(config.toAbsolutePath().normalize());
        } catch (IOException | SecurityException unavailable) {
            original = null;
            LogUtils.getLogger().warn("Cannot identify config directory. Paused saves will be skipped.", unavailable);
        }
    }

    public static boolean canSave() {
        if (!SaveMode.isPaused()) return true;
        Directory root = original;
        if (root == null) return false;
        try {
            return root.equals(Directory.read(root.path()));
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    /** Null means a paused session no longer owns a usable directory. */
    public static Path fileForSave(String name) {
        if (!SaveMode.isPaused()) return root().resolve(name);
        return canSave() ? original.path().resolve(name) : null;
    }

    public static void checkWrite() throws IOException {
        if (!canSave()) throw new IOException("Config directory unavailable or replaced while Dash is paused");
    }

    public static void discardTemporary(Path temporary) throws IOException {
        if (canSave()) Files.deleteIfExists(temporary);
    }

    static void saveOnExit(String component, Runnable save) {
        if (!canSave()) return;
        try {
            save.run();
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Could not save {} during shutdown", component, failure);
        }
    }
}
