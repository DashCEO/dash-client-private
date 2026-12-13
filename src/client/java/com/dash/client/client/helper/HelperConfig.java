package com.dash.client.client.helper;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.dash.client.client.DashConfigSession;
import com.dash.client.client.SaveMode;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;

/** Validated immutable settings. File I/O is serialized on one bounded worker. */
public final class HelperConfig {
    public enum Anchor { UNKNOWN, PLAYER, TARGET_BLOCK }
    public enum Shape { CIRCLE, BOX }
    public record Mechanic(double radius, double width, double depth, double height, Anchor anchor, Shape shape,
                           String source, double cooldownSeconds, String confirmationMessage) {
        public Mechanic {
            if (!finiteRange(radius, 0, 64) || !finiteRange(width, 0, 64) || !finiteRange(depth, 0, 64)
                    || !finiteRange(height, 0, 32) || !finiteRange(cooldownSeconds, 0, 86400)
                    || anchor == null || shape == null || source == null || source.length() > 256
                    || confirmationMessage == null || confirmationMessage.length() > 256) {
                throw new IllegalArgumentException("Invalid helper mechanic");
            }
            source = ItemRegistry.bounded(source, 256);
            confirmationMessage = ItemRegistry.bounded(confirmationMessage, 256);
        }
        public static Mechanic unknown() {
            return new Mechanic(0, 0, 0, 0, Anchor.UNKNOWN, Shape.CIRCLE, "", 0, "");
        }
        public boolean geometryKnown() {
            return !source.isBlank() && anchor != Anchor.UNKNOWN
                    && (shape == Shape.CIRCLE ? radius > 0 : width > 0 && depth > 0);
        }
    }
    public record Values(int version, boolean enabled, boolean detector, boolean cooldowns, boolean radius,
                         boolean showTrap, boolean showSlab, boolean hud, boolean names, boolean times, boolean ready,
                         double opacity, double thickness, int color, double renderDistance, double hudScale,
                         double hudOpacity, double hudX, double hudY, boolean diagnostics, String mode, Mechanic trap, Mechanic slab) {
        public Values {
            if (version != 1 || trap == null || slab == null || !finiteRange(opacity, 0, .8)
                    || !finiteRange(thickness, .5, 5) || !finiteRange(renderDistance, 4, 128)
                    || !finiteRange(hudScale, .5, 2) || !finiteRange(hudOpacity, .2, 1)
                    || !finiteRange(hudX, 0, 1) || !finiteRange(hudY, 0, 1)) {
                throw new IllegalArgumentException("Invalid helper settings");
            }
            color |= 0xff000000;
            mode = ItemRegistry.bounded(mode, 64);
        }
    }
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static volatile Values values = defaults(false);
    private static volatile String status = "Settings not loaded";
    private static ThreadPoolExecutor worker;
    private static long revision;

    private HelperConfig() {}
    public static Values get() { return values; }
    public static String status() { return status; }
    private static final String FILE_NAME = "dash-helper.json";
    public static Path file() { return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME); }

    private static boolean finiteRange(double value, double min, double max) {
        return Double.isFinite(value) && value >= min && value <= max;
    }

    public static Values defaults(boolean enabled) {
        return new Values(1, enabled, true, true, true, true, true, true, true, true, true,
                .12, 1.8, 0xff61abff, 48, 1, .9, .02, .62, false, "", Mechanic.unknown(), Mechanic.unknown());
    }

    private static synchronized ThreadPoolExecutor worker() {
        if (worker == null || worker.isShutdown()) {
            worker = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2), task -> {
                Thread thread = new Thread(task, "Dash-Helper-Config");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());
            worker.allowCoreThreadTimeOut(true);
        }
        return worker;
    }

    public static void loadAsync() {
        final long before;
        synchronized (HelperConfig.class) { before = revision; }
        worker().execute(() -> {
            try {
                if (SaveMode.isPaused()) return;
                ItemRegistry.reload();
                if (SaveMode.isPaused()) return;
                Path path = file();
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 65536)
                        throw new IOException("Settings must be a regular file up to 64 KiB");
                    Values parsed;
                    try (var reader = Files.newBufferedReader(path)) {
                        parsed = JSON.fromJson(reader, Values.class);
                    }
                    if (parsed == null) throw new IllegalArgumentException("Empty settings");
                    synchronized (HelperConfig.class) { if (revision == before) values = parsed; }
                    status = "Settings loaded";
                } else {
                    Path legacy = path.resolveSibling("dash-ft-trap-preview.properties");
                    boolean enabled = false;
                    if (Files.isRegularFile(legacy, LinkOption.NOFOLLOW_LINKS) && Files.size(legacy) <= 8192) {
                        Properties props = new Properties();
                        try (var reader = Files.newBufferedReader(legacy)) { props.load(reader); }
                        enabled = Boolean.parseBoolean(props.getProperty("enabled", "false"));
                    }
                    synchronized (HelperConfig.class) { if (revision == before) values = defaults(enabled); }
                    write(values);
                    status = "Helper settings created; existing trap configuration preserved";
                }
            } catch (IOException | RuntimeException error) {
                status = "Settings error; current settings retained";
                LogUtils.getLogger().warn("Could not load helper settings", error);
            }
        });
    }

    public static synchronized boolean set(String field, Object requested) {
        try {
            var obj = JSON.toJsonTree(values).getAsJsonObject();
            String[] parts = field.split("\\.", 2);
            var dest = obj;
            if (parts.length == 2) {
                if (!parts[0].equals("trap") && !parts[0].equals("slab")) return false;
                dest = obj.getAsJsonObject(parts[0]);
            }
            String key = parts[parts.length - 1];
            if (!dest.has(key) || key.equals("version")) return false;
            dest.add(key, JSON.toJsonTree(requested));
            Values checked = JSON.fromJson(obj, Values.class);
            if (checked == null) return false;
            values = checked;
            revision++;
            worker().execute(() -> {
                try {
                    write(values);
                    status = "Settings saved";
                } catch (IOException | RuntimeException error) {
                    status = "Settings could not be saved";
                    LogUtils.getLogger().warn("Could not save helper settings", error);
                }
            });
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    public static Object value(String field) {
        Values c = values;
        if (field.startsWith("trap.") || field.startsWith("slab.")) {
            Mechanic m = field.startsWith("trap.") ? c.trap() : c.slab();
            return switch (field.substring(field.indexOf('.') + 1)) {
                case "radius" -> m.radius(); case "width" -> m.width(); case "depth" -> m.depth();
                case "height" -> m.height(); case "anchor" -> m.anchor().ordinal(); case "shape" -> m.shape().ordinal();
                case "source" -> m.source(); case "cooldownSeconds" -> m.cooldownSeconds();
                case "confirmationMessage" -> m.confirmationMessage();
                default -> throw new IllegalArgumentException("Unknown mechanic setting");
            };
        }
        return switch (field) {
            case "enabled" -> c.enabled(); case "detector" -> c.detector(); case "cooldowns" -> c.cooldowns();
            case "radius" -> c.radius(); case "showTrap" -> c.showTrap(); case "showSlab" -> c.showSlab();
            case "hud" -> c.hud(); case "names" -> c.names(); case "times" -> c.times(); case "ready" -> c.ready();
            case "opacity" -> c.opacity(); case "thickness" -> c.thickness(); case "color" -> c.color();
            case "renderDistance" -> c.renderDistance(); case "hudScale" -> c.hudScale();
            case "hudOpacity" -> c.hudOpacity(); case "hudX" -> c.hudX(); case "hudY" -> c.hudY();
            case "diagnostics" -> c.diagnostics();
            case "mode" -> c.mode();
            default -> throw new IllegalArgumentException("Unknown helper setting");
        };
    }

    public static String encoded() { return JSON.toJson(values); }

    public static Values decode(String encoded) {
        if (encoded == null || encoded.length() > 65536) throw new IllegalArgumentException("Settings too large");
        Values next = JSON.fromJson(encoded, Values.class);
        if (next == null) throw new IllegalArgumentException("Empty helper profile");
        return next;
    }

    public static synchronized void apply(Values next) {
        if (next == null) throw new IllegalArgumentException("Empty helper configuration");
        values = next;
        revision++;
        worker().execute(() -> {
            try { write(values); }
            catch (IOException | RuntimeException error) { LogUtils.getLogger().warn("Could not save imported helper settings", error); }
        });
    }

    public static void reloadRegistry() {
        worker().execute(() -> {
            if (SaveMode.isPaused()) return;
            try { ItemRegistry.reload(); }
            catch (RuntimeException error) { LogUtils.getLogger().warn("Could not refresh helper registry", error); }
        });
    }

    public static synchronized void stopWorker() {
        if (worker != null) worker.shutdown();
    }

    static void write(Values data) throws IOException {
        Path target = DashConfigSession.fileForSave(FILE_NAME);
        if (target == null) throw new IOException("Helper config directory unavailable after Pause");
        if (Files.isSymbolicLink(target)) throw new IOException("Refusing symbolic-link configuration");
        Path temporary = Files.createTempFile(target.getParent(), ".dash-helper-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(data));
            DashConfigSession.checkWrite();
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { DashConfigSession.discardTemporary(temporary); }
    }
}
