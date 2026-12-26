package com.dash.client.client.runtime;

import com.dash.client.DashClient;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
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

import static com.dash.client.client.runtime.LoaderControl.readObject;

/** Startup receipt and independent installation-bound Pause/Remove requests. */
public final class LoaderRuntimeBridge {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_LINE = 8192;
    private static final int MAX_PAYLOAD = 6144;
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean STOPPING = new AtomicBoolean();
    private static final AtomicReference<AsynchronousFileChannel> PIPE = new AtomicReference<>();
    private static final AtomicReference<Future<Integer>> PENDING = new AtomicReference<>();
    private static volatile ThreadPoolExecutor worker;
    private static volatile ThreadPoolExecutor ioWorker;
    private static volatile ScheduledThreadPoolExecutor watchdog;
    private static volatile Future<?> operation;
    private static volatile LoaderControl.CachedLaunch cachedLaunch;
    // Kept separate from the ephemeral pipe and its watchdog. Drain accepted requests on normal exit.
    private static final ThreadPoolExecutor CONTROL = new ThreadPoolExecutor(0, 1, 100, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                Thread thread = new Thread(task, "Dash-Loader-Control"); thread.setDaemon(false); return thread;
            });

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

    public static void notifyPaused() {
        publish("pause");
    }

    public static CompletableFuture<Boolean> requestRemoval() {
        return publish("remove");
    }

    public static boolean usesSessionCache() {
        return cachedLaunch != null;
    }

    /** Observe the installation and consumed request without touching either on the game thread. */
    public static CompletableFuture<Boolean> installationRemoved() {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    Path game = FabricLoader.getInstance().getGameDir().toRealPath();
                    Path mods = game.resolve(LoaderControl.MODS);
                    Path control = game.resolve(LoaderControl.CONTROL);
                    return Files.isDirectory(mods, LinkOption.NOFOLLOW_LINKS) && mods.toRealPath().equals(mods)
                            && Files.isDirectory(control, LinkOption.NOFOLLOW_LINKS) && control.toRealPath().equals(control)
                            && Files.notExists(game.resolve(LoaderControl.INSTALLED), LinkOption.NOFOLLOW_LINKS)
                            && Files.notExists(control.resolve("remove.json"), LinkOption.NOFOLLOW_LINKS);
                } catch (IOException | RuntimeException ignored) { return false; }
            }, CONTROL);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private static CompletableFuture<Boolean> publish(String action) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    FabricLoader loader = FabricLoader.getInstance();
                    LoaderControl.publish(loader.getGameDir(), runtimeOrigin(loader), action, cachedLaunch);
                    LOGGER.info("Dash Loader request queued ({})", action);
                    return true;
                } catch (IOException | RuntimeException error) {
                    // Never log control file contents, keys or user paths.
                    LOGGER.warn("Dash Loader request not queued ({}: {})", action, error.getClass().getSimpleName());
                    return false;
                }
            }, CONTROL);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            LOGGER.warn("Dash Loader request queue unavailable ({})", action);
            return CompletableFuture.completedFuture(false);
        }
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
                Path file = directory.resolve(LoaderControl.CONTROL).resolve("launch-session.json");
                if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
                Intent intent = loadIntent(file, directory, Instant.now().getEpochSecond());
                secret = HexFormat.of().parseHex(intent.secret());
                FabricLoader loader = FabricLoader.getInstance();
                Path origin = runtimeOrigin(loader);
                Receipt receipt = collectReceipt(intent, loader, origin);
                var verified = LoaderControl.verifyCachedLaunch(directory, origin, intent.sessionId(),
                        receipt.runtimeVersion(), receipt.runtimeSha256(), STOPPING::get);
                exchange(intent, receipt, secret);
                cachedLaunch = verified;
                if (verified != null) LOGGER.info("Dash Runtime uses a separate verified Loader cache for this session");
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
        CONTROL.shutdown();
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
        // Minecraft may exit explicitly rather than waiting for non-daemon workers.
        try {
            if (!CONTROL.awaitTermination(10, TimeUnit.SECONDS)) LOGGER.warn("Dash control queue still busy at shutdown");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    static Intent loadIntent(Path file, Path actualDirectory, long now) throws IOException {
        Path directory = actualDirectory.toRealPath();
        Path parent = directory.resolve(LoaderControl.CONTROL);
        if (!file.toAbsolutePath().normalize().equals(parent.resolve("launch-session.json"))
                || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !parent.toRealPath().equals(parent)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new BridgeException("invalid intent location");
        return parseIntent(LoaderControl.readFile(file), directory, now);
    }

    static Intent parseIntent(String text, Path actualDirectory, long now) throws IOException {
        Map<String, String> fields = readObject(text, Set.of("schema", "application", "sessionId", "pipeName", "secret", "expiresUnix", "gameDirectory", "loaderPid"));
        String session = fields.get("sessionId"), secret = fields.get("secret");
        if (!"1".equals(fields.get("schema")) || !"DashVisualsLoader".equals(fields.get("application"))
                || !lowerHex(session, 32) || !lowerHex(secret, 64)
                || !("\\\\.\\pipe\\DashVisuals.Runtime.v1." + session).equals(fields.get("pipeName"))) throw new BridgeException("invalid intent identity");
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

    private static long integer(String value) throws IOException {
        if (value == null || !value.matches("[0-9]{1,18}")) throw new BridgeException("invalid integer field");
        try { return Long.parseLong(value); } catch (NumberFormatException ignored) { throw new BridgeException("integer out of range"); }
    }

    private static boolean lowerHex(String value, int length) {
        return value != null && value.length() == length && value.matches("[0-9a-f]+");
    }

    private static Path runtimeOrigin(FabricLoader loader) throws IOException {
        ModContainer mod = loader.getModContainer(DashClient.MOD_ID).orElseThrow(() -> new BridgeException("runtime mod unavailable"));
        ModOrigin origin = mod.getOrigin();
        if (origin.getKind() != ModOrigin.Kind.PATH || origin.getPaths().size() != 1) throw new BridgeException("runtime must load from one installed JAR");
        return origin.getPaths().getFirst();
    }

    private static Receipt collectReceipt(Intent intent, FabricLoader loader, Path origin) throws IOException, GeneralSecurityException {
        checkCancelled();
        Path jar = origin.toRealPath();
        if (!Files.isRegularFile(jar) || !jar.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new BridgeException("runtime JAR unavailable");
        }
        String hash = LoaderControl.sha256(jar, STOPPING::get);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!arch.equals("amd64") && !arch.equals("x86_64")) throw new BridgeException("runtime JVM is not x64");
        return new Receipt(1, intent.sessionId(), ProcessHandle.current().pid(), intent.gameDirectory().toString(),
                version(loader, "minecraft"), version(loader, "fabricloader"), version(loader, DashClient.MOD_ID),
                hash, Runtime.version().feature(), "x64", true);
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
