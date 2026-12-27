package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;

/** Saved preferences only. Applying a profile never starts or resumes a run. */
record WardenSettings(Mode mode, int limit, String coordinates, int movementSmoothness, int cameraSmoothness, int styleId) {
    enum Mode {
        FULL, COUNT;
        String label() {
            return this == FULL ? text("Повний інвентар", "Полный инвентарь", "Inventory full")
                    : text("За кількістю скринь", "По числу сундуков", "Chest count");
        }
    }

    static final int MAX_CHESTS = 100;
    private static WardenSettings current = new WardenSettings(Mode.FULL, 5, "",
            WardenMotion.DEFAULT_MOVEMENT, WardenMotion.DEFAULT_CAMERA);
    private static CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);
    private static boolean selecting;
    private static volatile boolean writeFailed;

    WardenSettings(Mode mode, int limit, String coordinates, int movementSmoothness, int cameraSmoothness) {
        this(mode, limit, coordinates, movementSmoothness, cameraSmoothness, 0);
    }

    WardenSettings {
        if (styleId < 0) throw new IllegalArgumentException("Invalid Warden style");
        if (movementSmoothness < 0 || movementSmoothness > 100 || cameraSmoothness < 0 || cameraSmoothness > 100)
            throw new IllegalArgumentException("Invalid Warden smoothness");
        if (mode == null || limit < 1 || limit > MAX_CHESTS || coordinates == null || coordinates.length() > 96)
            throw new IllegalArgumentException("Invalid Warden settings");
        coordinates = coordinates.strip();
        parseTargets(coordinates);
    }

    static WardenSettings current() { return current; }
    boolean reached(int count) { return mode == Mode.COUNT && count >= limit; }
    List<BlockPos> targets() { return parseTargets(coordinates); }

    private static List<BlockPos> parseTargets(String text) {
        if (text.isEmpty()) return List.of();
        var targets = new LinkedHashSet<BlockPos>();
        for (String triple : text.split(";", -1)) {
            String[] parts = triple.strip().split("[,\\s]+");
            if (parts.length != 3) throw new IllegalArgumentException("Expected X Y Z");
            int x = Integer.parseInt(parts[0]), y = Integer.parseInt(parts[1]), z = Integer.parseInt(parts[2]);
            if (x < -30_000_000 || x >= 30_000_000 || z < -30_000_000 || z >= 30_000_000 || y < -2048 || y > 2047)
                throw new IllegalArgumentException("Outside world bounds");
            targets.add(new BlockPos(x, y, z));
        }
        return List.copyOf(targets);
    }

    static boolean setMode(int index) {
        return index >= 0 && index < Mode.values().length && update(new WardenSettings(Mode.values()[index],
                current.limit, current.coordinates, current.movementSmoothness, current.cameraSmoothness, current.styleId));
    }

    static boolean setLimit(int count) {
        return count >= 1 && count <= MAX_CHESTS && update(new WardenSettings(current.mode, count, current.coordinates,
                current.movementSmoothness, current.cameraSmoothness, current.styleId));
    }

    static boolean setCoordinates(String coordinates) {
        try { return update(new WardenSettings(current.mode, current.limit, coordinates,
                current.movementSmoothness, current.cameraSmoothness, current.styleId)); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    static boolean setMovementSmoothness(int percent) {
        return percent >= 0 && percent <= 100 && update(new WardenSettings(current.mode, current.limit,
                current.coordinates, percent, current.cameraSmoothness, current.styleId));
    }

    static boolean setCameraSmoothness(int percent) {
        return percent >= 0 && percent <= 100 && update(new WardenSettings(current.mode, current.limit,
                current.coordinates, current.movementSmoothness, percent, current.styleId));
    }

    static boolean setStyleId(int id) {
        if (id < 0 || (id != 0 && !WardenTeach.styleIds().contains(id))) return false;
        return update(current.withStyle(id));
    }

    private WardenSettings withStyle(int id) {
        return new WardenSettings(mode, limit, coordinates, movementSmoothness, cameraSmoothness, id);
    }

    static String styleLabel() {
        return text("Стиль руху", "Стиль движения", "Movement style");
    }

    static String styleName(int id) {
        return id == 0 ? text("Вручну", "Вручную", "Manual") : "Teach" + id;
    }

    static String movementLabel() {
        return text("Плавність руху", "Плавность движения", "Movement smoothness");
    }

    static String cameraLabel() {
        return text("Плавність камери", "Плавность камеры", "Camera smoothness");
    }

    static void capture(Properties values) {
        current.writeTo(values);
    }

    private void writeTo(Properties values) {
        values.setProperty("warden.mode", mode.name());
        values.setProperty("warden.limit", Integer.toString(limit));
        values.setProperty("warden.targets", coordinates);
        values.setProperty("warden.movementSmoothness", Integer.toString(movementSmoothness));
        values.setProperty("warden.cameraSmoothness", Integer.toString(cameraSmoothness));
        values.setProperty("warden.styleId", Integer.toString(styleId));
    }

    static boolean apply(Properties values) {
        try { return update(read(values, current.styleId)); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static WardenSettings read(Properties values, int defaultStyle) {
        // Profiles created before Teach have no say over a user's current choice.
        int style = Integer.parseInt(values.getProperty("warden.styleId", Integer.toString(defaultStyle)));
        if (style > 0 && !WardenTeach.styleIds().contains(style)) style = 0;
        return new WardenSettings(Mode.valueOf(values.getProperty("warden.mode", current.mode.name())),
                Integer.parseInt(values.getProperty("warden.limit", Integer.toString(current.limit))),
                values.getProperty("warden.targets", current.coordinates),
                Integer.parseInt(values.getProperty("warden.movementSmoothness", Integer.toString(current.movementSmoothness))),
                Integer.parseInt(values.getProperty("warden.cameraSmoothness", Integer.toString(current.cameraSmoothness))),
                style);
    }

    private static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("dash-warden.properties"); }

    static void load() {
        flush();
        try {
            Properties values = InventoryBindSupport.load(file());
            current = read(values, 0);
            if (!values.containsKey("warden.styleId")) WardenTeach.recoverFirstDraft();
        }
        catch (IOException | IllegalArgumentException invalid) {
            LogUtils.getLogger().warn("Could not load Warden preferences", invalid);
        }
    }

    static void flush() { writes.join(); }

    // Queue the preference before returning from /ai stop. Shutdown can drain
    // both disk writes without waiting for the next Minecraft client tick.
    static CompletableFuture<Void> selectAfterSave(int id, CompletableFuture<Void> saved) {
        WardenSettings next = current.withStyle(id);
        selecting = true;
        var persisted = enqueue(next, CompletableFuture.allOf(writes, saved));
        return persisted.whenCompleteAsync((ignored, failure) -> {
            selecting = false;
            if (failure == null) current = next;
        }, Minecraft.getInstance());
    }

    private static boolean update(WardenSettings next) {
        if (selecting) return false;
        if (next.equals(current) && !writeFailed) return true;
        if (SaveMode.isPaused()) return false;
        current = next;
        enqueue(next, writes);
        return true;
    }

    private static CompletableFuture<Void> enqueue(WardenSettings next, CompletableFuture<Void> ready) {
        Properties values = new Properties();
        next.writeTo(values);
        var persisted = ready.thenRunAsync(() -> {
            try {
                DashConfigSession.checkWrite();
                InventoryBindSupport.save(file(), values, "Dash Client Auto Warden");
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }, Util.ioPool());
        writes = persisted.handle((ignored, error) -> {
            writeFailed = error != null;
            if (error != null) LogUtils.getLogger().warn("Could not save Auto Warden settings", error);
            return null;
        });
        return persisted;
    }
}
