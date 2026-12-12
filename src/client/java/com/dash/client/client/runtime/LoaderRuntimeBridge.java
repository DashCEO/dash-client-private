package com.dash.client.client.runtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.mojang.logging.LogUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.slf4j.Logger;

/** One-use receipt for a normally loaded Fabric mod. Never attaches to or modifies another JVM. */
public final class LoaderRuntimeBridge {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_LINE = 8192;
    private static final int MAX_PAYLOAD = 6144;
    private static final long MAX_JAR_BYTES = 512L * 1024 * 1024;
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean STOPPING = new AtomicBoolean();
    private static final AtomicReference<AsynchronousFileChannel> PIPE = new AtomicReference<>();
    private static final AtomicReference<Future<Integer>> PENDING = new AtomicReference<>();
    private static volatile ThreadPoolExecutor worker;
    private static volatile ThreadPoolExecutor ioWorker;
    private static volatile ScheduledThreadPoolExecutor watchdog;
    private static volatile Future<?> operation;

    record Intent(String sessionId, String pipeName, String secret, long expiresUnix, Path gameDirectory, long loaderPid) {}
    record Receipt(int schema, String sessionId, long pid, String gameDirectory, String minecraftVersion,
                   String fabricLoader, String runtimeVersion, String runtimeSha256, int javaMajor,
                   String javaArchitecture, boolean initialized) {}

    private LoaderRuntimeBridge() {}

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) return;
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            if (client.getWindow() != null) start();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> stop());
    }

    private static void start() {
        if (!System.getProperty("os.name", "").startsWith("Windows") || !STARTED.compareAndSet(false, true)) return;
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "Dash-Loader-IPC"); thread.setDaemon(true); return thread;
        });
        watchdog = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "Dash-Loader-IPC-Timeout"); thread.setDaemon(true); return thread;
        });
        watchdog.setRemoveOnCancelPolicy(true);
        watchdog.schedule(() -> { STOPPING.set(true); closePipe(); }, 20, TimeUnit.SECONDS);
        operation = worker.submit(() -> {
            byte[] secret = null;
            try {
                Path directory = FabricLoader.getInstance().getGameDir().toRealPath();
                Path file = directory.resolve(".dash-loader").resolve("launch-session.json");
                if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
                Intent intent = loadIntent(file, directory, Instant.now().getEpochSecond());
                secret = HexFormat.of().parseHex(intent.secret());
                Receipt receipt = collectReceipt(intent);
                exchange(intent, receipt, secret);
                LOGGER.info("Dash loader initialization receipt sent: runtime {}, Minecraft {}, Fabric {}",
                        receipt.runtimeVersion(), receipt.minecraftVersion(), receipt.fabricLoader());
            } catch (Exception error) {
                // Parser/OS errors may contain input or paths. Never include the intent, secret or raw exception text.
                String reason = error instanceof BridgeException ? error.getMessage() : error.getClass().getSimpleName();
                LOGGER.warn("Dash loader initialization receipt was not sent ({})", reason);
            } finally {
                if (secret != null) Arrays.fill(secret, (byte) 0);
                closePipe();
                stopIoWorker();
                watchdog.shutdownNow(); worker.shutdown();
            }
        });
    }

    private static void stop() {
        STOPPING.set(true);
        Future<?> task = operation;
        if (task != null) task.cancel(true);
        var timeout = watchdog;
        if (timeout != null && !timeout.isShutdown()) {
            try { timeout.execute(LoaderRuntimeBridge::closePipe); } catch (RuntimeException ignored) { }
            timeout.shutdown();
        }
        var executor = worker;
        if (executor != null) executor.shutdownNow();
    }

    static Intent loadIntent(Path file, Path actualDirectory, long now) throws IOException {
        Path directory = actualDirectory.toRealPath();
        Path parent = directory.resolve(".dash-loader");
        if (!file.toAbsolutePath().normalize().equals(parent.resolve("launch-session.json"))
                || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !parent.toRealPath().equals(parent)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new BridgeException("invalid intent location");
        ByteBuffer buffer = ByteBuffer.allocate(MAX_LINE + 1);
        Set<OpenOption> options = Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try (var channel = Files.newByteChannel(file, options)) {
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) { }
        }
        if (buffer.position() > MAX_LINE) throw new BridgeException("intent exceeds limit");
        String text = StandardCharsets.UTF_8.newDecoder().decode(buffer.flip()).toString();
        return parseIntent(text, directory, now);
    }

    static Intent parseIntent(String text, Path actualDirectory, long now) throws IOException {
        Map<String, String> fields = readObject(text, Set.of("schema", "application", "sessionId", "pipeName", "secret", "expiresUnix", "gameDirectory", "loaderPid"));
        String session = fields.get("sessionId"), secret = fields.get("secret");
        if (!"1".equals(fields.get("schema")) || !"DashClientLoader".equals(fields.get("application"))
                || !lowerHex(session, 32) || !lowerHex(secret, 64)
                || !("\\\\.\\pipe\\DashClient.Runtime.v1." + session).equals(fields.get("pipeName"))) throw new BridgeException("invalid intent identity");
        long expires = integer(fields.get("expiresUnix")), loaderPid = integer(fields.get("loaderPid"));
        if (expires <= now || expires - now > 600 || loaderPid <= 0 || loaderPid > Integer.MAX_VALUE) throw new BridgeException("expired or invalid intent");
        String configuredDirectory = fields.get("gameDirectory");
        if (configuredDirectory == null || configuredDirectory.length() > 4096
                || configuredDirectory.codePoints().anyMatch(Character::isISOControl)) throw new BridgeException("invalid game directory");
        Path expected = Path.of(configuredDirectory);
        if (!expected.isAbsolute() || !expected.toRealPath().equals(actualDirectory.toRealPath())) throw new BridgeException("game directory mismatch");
        if (ProcessHandle.of(loaderPid).filter(ProcessHandle::isAlive).isEmpty()) throw new BridgeException("loader process unavailable");
        return new Intent(session, fields.get("pipeName"), secret, expires, actualDirectory.toRealPath(), loaderPid);
    }

    private static Map<String, String> readObject(String text, Set<String> allowed) throws IOException {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_LINE) throw new BridgeException("JSON exceeds limit");
        Map<String, String> values = new LinkedHashMap<>();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!allowed.contains(key) || values.containsKey(key)) throw new BridgeException("invalid JSON field");
                JsonToken token = reader.peek();
                boolean numeric = key.equals("schema") || key.equals("expiresUnix") || key.equals("loaderPid");
                if (token != (numeric ? JsonToken.NUMBER : JsonToken.STRING)) throw new BridgeException("invalid JSON value");
                values.put(key, reader.nextString());
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || !values.keySet().equals(allowed)) throw new BridgeException("incomplete JSON object");
        } catch (IllegalStateException error) { throw new BridgeException("invalid JSON object"); }
        return values;
    }

    private static long integer(String value) throws IOException {
        if (value == null || !value.matches("[0-9]{1,18}")) throw new BridgeException("invalid integer field");
        try { return Long.parseLong(value); } catch (NumberFormatException ignored) { throw new BridgeException("integer out of range"); }
    }

    private static boolean lowerHex(String value, int length) {
        return value != null && value.length() == length && value.matches("[0-9a-f]+");
    }

    private static Receipt collectReceipt(Intent intent) throws IOException, GeneralSecurityException {
        checkCancelled();
        FabricLoader loader = FabricLoader.getInstance();
        ModContainer mod = loader.getModContainer("dash-client").orElseThrow(() -> new BridgeException("runtime mod unavailable"));
        ModOrigin origin = mod.getOrigin();
        if (origin.getKind() != ModOrigin.Kind.PATH || origin.getPaths().size() != 1) throw new BridgeException("runtime must load from one installed JAR");
        Path jar = origin.getPaths().getFirst().toRealPath();
        if (!Files.isRegularFile(jar) || !jar.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                || Files.size(jar) <= 0 || Files.size(jar) > MAX_JAR_BYTES) throw new BridgeException("runtime JAR unavailable");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        long total = 0;
        try (var input = Files.newInputStream(jar)) {
            int count;
            while ((count = input.read(block)) >= 0) {
                checkCancelled(); total += count;
                if (total > MAX_JAR_BYTES) throw new BridgeException("runtime JAR exceeds limit");
                sha.update(block, 0, count);
            }
        }
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!arch.equals("amd64") && !arch.equals("x86_64")) throw new BridgeException("runtime JVM is not x64");
        return new Receipt(1, intent.sessionId(), ProcessHandle.current().pid(), intent.gameDirectory().toString(),
                version(loader, "minecraft"), version(loader, "fabricloader"), version(loader, "dash-client"),
                HexFormat.of().formatHex(sha.digest()), Runtime.version().feature(), "x64", true);
    }

    private static String version(FabricLoader loader, String id) throws IOException {
        String value = loader.getModContainer(id).orElseThrow(() -> new BridgeException("required runtime metadata unavailable"))
                .getMetadata().getVersion().getFriendlyString();
        if (value.isBlank() || value.length() > 128 || value.codePoints().anyMatch(Character::isISOControl)) throw new BridgeException("invalid runtime metadata");
        return value;
    }

    static void exchange(Intent intent, Receipt receipt, byte[] secret) throws IOException, GeneralSecurityException {
        checkCancelled();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        AsynchronousFileChannel connection = null;
        while (connection == null) {
            checkCancelled();
            try { connection = AsynchronousFileChannel.open(Path.of(intent.pipeName()),
                    Set.of(StandardOpenOption.READ, StandardOpenOption.WRITE), ioWorker()); }
            catch (IOException unavailable) {
                if (System.nanoTime() >= deadline) throw new BridgeException("loader pipe unavailable");
                try { Thread.sleep(100); } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new BridgeException("operation cancelled"); }
            }
        }
        PIPE.set(connection);
        try (AsynchronousFileChannel pipe = connection) {
            checkCancelled();
            Map<String, String> challenge = readObject(readLine(pipe, deadline), Set.of("schema", "challenge"));
            if (!"1".equals(challenge.get("schema")) || !lowerHex(challenge.get("challenge"), 64)) throw new BridgeException("invalid loader challenge");
            if (Instant.now().getEpochSecond() >= intent.expiresUnix()) throw new BridgeException("launch intent expired");
            byte[] payload = JSON.toJson(receipt).getBytes(StandardCharsets.UTF_8);
            if (payload.length > MAX_PAYLOAD) throw new BridgeException("receipt exceeds limit");
            String encoded = Base64.getEncoder().encodeToString(payload);
            String mac = calculateMac(secret, challenge.get("challenge"), encoded);
            byte[] response = (JSON.toJson(Map.of("payload", encoded, "mac", mac)) + "\n").getBytes(StandardCharsets.UTF_8);
            if (response.length > MAX_LINE) throw new BridgeException("response exceeds limit");
            ByteBuffer outgoing = ByteBuffer.wrap(response);
            while (outgoing.hasRemaining()) await(pipe.write(outgoing, 0), deadline);
        } finally { PIPE.compareAndSet(connection, null); stopIoWorker(); }
    }

    static String calculateMac(byte[] secret, String challenge, String payload) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(("DashRuntime-v1\n" + challenge + "\n" + payload).getBytes(StandardCharsets.US_ASCII)));
    }

    private static String readLine(AsynchronousFileChannel input, long deadline) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ByteBuffer chunk = ByteBuffer.allocate(256);
        while (bytes.size() < MAX_LINE) {
            checkCancelled();
            chunk.clear();
            chunk.limit(Math.min(chunk.capacity(), MAX_LINE - bytes.size()));
            int count = await(input.read(chunk, 0), deadline);
            if (count < 0) throw new BridgeException("loader pipe disconnected");
            chunk.flip();
            while (chunk.hasRemaining()) {
                int value = chunk.get() & 255;
                if (bytes.size() + 1 > MAX_LINE) throw new BridgeException("challenge exceeds limit");
                if (value == '\n') {
                    if (chunk.hasRemaining()) throw new BridgeException("unexpected challenge data");
                    return bytes.toString(StandardCharsets.US_ASCII);
                }
                if (value > 127 || value == 0) throw new BridgeException("invalid challenge encoding");
                bytes.write(value);
            }
        }
        throw new BridgeException("challenge exceeds limit");
    }

    private static int await(Future<Integer> operation, long deadline) throws IOException {
        PENDING.set(operation);
        try {
            long left = deadline - System.nanoTime();
            if (left <= 0) throw new TimeoutException();
            return operation.get(left, TimeUnit.NANOSECONDS);
        } catch (TimeoutException | CancellationException error) {
            operation.cancel(true);
            throw new BridgeException("loader pipe operation timed out or cancelled");
        } catch (InterruptedException error) {
            operation.cancel(true); Thread.currentThread().interrupt();
            throw new BridgeException("operation cancelled");
        } catch (ExecutionException error) {
            throw new BridgeException("loader pipe operation failed");
        } finally { PENDING.compareAndSet(operation, null); }
    }

    private static synchronized ThreadPoolExecutor ioWorker() {
        if (ioWorker == null || ioWorker.isShutdown()) {
            ioWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), task -> {
                Thread thread = new Thread(task, "Dash-Loader-IPC-IO"); thread.setDaemon(true); return thread;
            });
        }
        return ioWorker;
    }

    private static synchronized void stopIoWorker() {
        if (ioWorker != null) ioWorker.shutdown();
    }

    private static void checkCancelled() throws IOException {
        if (STOPPING.get() || Thread.currentThread().isInterrupted()) throw new BridgeException("operation cancelled");
    }

    private static void closePipe() {
        Future<Integer> waiting = PENDING.getAndSet(null);
        if (waiting != null) waiting.cancel(true);
        AsynchronousFileChannel pipe = PIPE.getAndSet(null);
        if (pipe != null) try { pipe.close(); } catch (IOException ignored) { }
    }

    private static final class BridgeException extends IOException {
        BridgeException(String message) { super(message); }
    }
}
