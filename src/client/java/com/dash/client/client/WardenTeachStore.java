package com.dash.client.client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;

/** One atomic file per style. A checkpoint includes the saved style as well as the
 * full training draft, so committing it never leaves an old draft to resume. */
final class WardenTeachStore {
    @FunctionalInterface interface WriteCheck { void check() throws IOException; }

    private record Slot(WardenStyle saved, WardenStyle draft, byte[] disk) {}
    private static final Slot INVALID = new Slot(null, null, null);
    private static final Pattern NAME = Pattern.compile("Teach([1-9][0-9]{0,9})\\.properties");
    private static final int MAX_BYTES = 256 * 1024;
    private static final System.Logger LOG = System.getLogger(WardenTeachStore.class.getName());

    private final Path directory;
    private final Executor io;
    private final WriteCheck guard;
    private final TreeMap<Integer, Slot> slots = new TreeMap<>();
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);

    WardenTeachStore(Path directory, Executor io) {
        this(directory, io, () -> {});
    }

    WardenTeachStore(Path directory, Executor io, WriteCheck guard) {
        this.directory = directory;
        this.io = io;
        this.guard = guard;
    }

    /** Startup only. Reserve unreadable slots so new sessions cannot overwrite them. */
    void load() {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                var name = NAME.matcher(file.getFileName().toString());
                if (!name.matches()) continue;
                int id;
                try { id = Integer.parseInt(name.group(1)); }
                catch (NumberFormatException invalidId) { continue; }
                try {
                    slots.put(id, decode(id, readBytes(file)));
                } catch (IOException | RuntimeException invalid) {
                    slots.put(id, INVALID);
                    LOG.log(System.Logger.Level.WARNING, "Cannot load Teach" + id + ". Keeping its file.", invalid);
                }
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException | SecurityException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "Could not enumerate Auto Warden styles", unavailable);
        }
    }

    synchronized List<Integer> styleIds() {
        return slots.entrySet().stream().filter(e -> e.getValue().saved != null).map(e -> e.getKey()).toList();
    }

    synchronized List<Integer> draftIds() {
        return slots.entrySet().stream().filter(e -> e.getValue().draft != null).map(e -> e.getKey()).toList();
    }

    synchronized int nextId() {
        int id = 1;
        while (slots.containsKey(id)) id++;
        return id;
    }

    synchronized WardenStyle style(int id) {
        Slot slot = slots.get(id);
        return slot == null || slot.saved == null ? null : slot.saved.copy();
    }

    synchronized WardenStyle draft(int id) {
        Slot slot = slots.get(id);
        return slot == null || slot.draft == null ? null : slot.draft.copy();
    }

    CompletableFuture<Void> checkpoint(int id, WardenStyle fullSnapshot) {
        return enqueue(id, fullSnapshot, false);
    }

    CompletableFuture<Void> finish(int id, WardenStyle fullSnapshot) {
        return enqueue(id, fullSnapshot, true);
    }

    void flush() {
        CompletableFuture<Void> pending;
        synchronized (this) { pending = tail; }
        pending.join();
    }

    private synchronized CompletableFuture<Void> enqueue(int id, WardenStyle style, boolean finish) {
        Slot old = slots.get(id);
        if (id <= 0 || old == INVALID || style == null || style.empty())
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Teach profile or slot"));
        WardenStyle snapshot = style.copy();
        // Keep the latest draft available even if a write fails. Never expose a new
        // saved style until its atomic replacement succeeds.
        slots.put(id, new Slot(old == null ? null : old.saved, snapshot, old == null ? null : old.disk));
        var write = tail.thenRunAsync(() -> {
            try { persist(id, snapshot, finish); }
            catch (IOException error) { throw new UncheckedIOException(error); }
        }, io);
        tail = write.handle((ignored, failure) -> null);
        return write;
    }

    private void persist(int id, WardenStyle snapshot, boolean finish) throws IOException {
        Slot previous;
        synchronized (this) { previous = slots.get(id); }
        WardenStyle saved = finish ? snapshot : previous.saved;
        byte[] bytes = encode(id, saved, finish ? null : snapshot);
        guard.check();
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid Teach directory");
        Path target = directory.resolve("Teach" + id + ".properties");
        Path temp = Files.createTempFile(directory, "Teach" + id + "-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer data = ByteBuffer.wrap(bytes);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            guard.check();
            // A different instance or an external edit must not be silently overwritten.
            byte[] current;
            try { current = readBytes(target); }
            catch (NoSuchFileException missing) { current = null; }
            if (!Arrays.equals(current, previous.disk)) throw new IOException("Teach file changed outside this session");
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try { guard.check(); Files.deleteIfExists(temp); }
            catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        synchronized (this) {
            WardenStyle latest = slots.get(id).draft;
            slots.put(id, new Slot(saved, finish && latest == snapshot ? null : latest, bytes));
        }
    }

    private static byte[] readBytes(Path file) throws IOException {
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("Oversized Teach file");
            return data;
        }
    }

    private static byte[] encode(int id, WardenStyle saved, WardenStyle draft) throws IOException {
        Properties file = new Properties();
        file.setProperty("format", "1");
        file.setProperty("id", Integer.toString(id));
        if (saved != null) putStyle(file, "saved.", saved);
        if (draft != null) putStyle(file, "draft.", draft);
        var bytes = new ByteArrayOutputStream();
        file.store(bytes, "Auto Warden Teach");
        if (bytes.size() > MAX_BYTES) throw new IOException("Oversized Teach file");
        return bytes.toByteArray();
    }

    private static void putStyle(Properties file, String prefix, WardenStyle style) {
        Properties fields = new Properties();
        style.write(fields);
        fields.forEach((key, value) -> file.put(prefix + key, value));
    }

    private static Slot decode(int id, byte[] data) throws IOException {
        Properties file = new Properties(), saved = new Properties(), draft = new Properties();
        file.load(new ByteArrayInputStream(data));
        if (!"1".equals(file.remove("format")) || !Integer.toString(id).equals(file.remove("id")) || file.isEmpty())
            throw new IOException("Invalid Teach header");
        for (String key : file.stringPropertyNames()) {
            if (key.startsWith("saved.")) saved.put(key.substring(6), file.getProperty(key));
            else if (key.startsWith("draft.")) draft.put(key.substring(6), file.getProperty(key));
            else throw new IOException("Unexpected Teach field");
        }
        return new Slot(readStyle(saved), readStyle(draft), data);
    }

    private static WardenStyle readStyle(Properties fields) throws IOException {
        if (fields.isEmpty()) return null;
        WardenStyle style = WardenStyle.read(fields);
        if (style.empty()) throw new IOException("Empty Teach profile");
        return style;
    }
}
