package com.dash.client.client.runtime;

import com.google.gson.Gson;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Durable requests for a Loader-managed installation. Never writes to the mods directory. */
public final class LoaderControl {
    static final String ROOT = ".dash-visuals";
    static final String MODS = ROOT + "/mods";
    static final String INSTALLED = MODS + "/dash-visuals.jar";
    static final String CONTROL = ROOT + "/.dash-loader";
    private static final String SESSIONS = CONTROL + "/fabric-";
    private static final int MAX_JSON = 8192;
    private static final long MAX_JAR = 512L * 1024 * 1024;
    private static final HexFormat HEX = HexFormat.of();
    private static final Set<String> GRANT_FIELDS = Set.of("schema", "installationId", "runtimeSha256", "secret");

    private LoaderControl() {}

    // Retain only the identity checked during this exact launch, never the session secret.
    record CachedLaunch(Path game, Path origin, String installationId, String sha256) {}

    static CachedLaunch verifyCachedLaunch(Path gameDirectory, Path originJar, String sessionId,
                                           String version, String hash, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        if (!sessionId.matches("[a-f0-9]{32}") || !hash.matches("[a-f0-9]{64}"))
            throw new IOException("Invalid launch identity");
        String folder = SESSIONS + sessionId;
        String list = folder + "/mods.txt";
        String modsProperty = System.getProperty("fabric.modsFolder", "").replace('\\', '/');
        String listProperty = System.getProperty("fabric.addMods", "").replace('\\', '/');
        Path game = gameDirectory.toRealPath();
        Path directory = game.resolve(CONTROL);
        Path installed = game.resolve(INSTALLED);
        if (!canonicalDirectory(game.resolve(ROOT)) || !canonicalDirectory(directory)
                || !canonicalDirectory(installed.getParent()) || !canonicalFile(installed))
            throw new IOException("Unverified DashVisuals installation");
        if (modsProperty.equals(MODS) && listProperty.isEmpty()) {
            if (!Files.notExists(game.resolve(list), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Launcher omitted the expected Fabric session arguments");
            if (!installed.equals(originJar.toAbsolutePath().normalize()) || !hash.equals(sha256(installed, cancelled)))
                throw new IOException("Unverified manual DashVisuals origin");
            return null;
        }
        if (!folder.equals(modsProperty) || !("@" + list).equals(listProperty))
            throw new IOException("Unexpected Fabric session arguments");

        Path mods = game.resolve(folder);
        Path inventory = game.resolve(list);
        Path cache = originJar.toAbsolutePath().normalize();
        if (!Path.of("").toRealPath().equals(game) || !canonicalDirectory(mods)
                || !canonicalFile(inventory) || !canonicalFile(cache)
                || !cache.endsWith(Path.of("visuals", "cache", hash, "dash-visuals-" + version + ".jar"))
                || !canonicalDirectory(cache.getParent()) || !canonicalDirectory(cache.getParent().getParent())
                || Files.isSameFile(installed, cache))
            throw new IOException("Invalid cached Runtime location");

        // Fabric consumes UTF-8 paths, one per line. Read only the bounded first entry.
        try (var input = Files.newInputStream(inventory, LinkOption.NOFOLLOW_LINKS);
             var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()))) {
            StringBuilder first = new StringBuilder();
            for (int c; (c = reader.read()) != -1 && c != '\n' && c != '\r'; ) {
                if (first.length() >= 32767) throw new IOException("Runtime path too long");
                first.append((char)c);
            }
            if (!cache.equals(Path.of(first.toString()))) throw new IOException("Unexpected Fabric Runtime origin");
        }
        var grant = readGrant(directory.resolve("control.json"));
        if (!hash.equals(grant.get("runtimeSha256")) || !hash.equals(sha256(installed, cancelled)))
            throw new IOException("Installed Runtime differs from the loaded Runtime");
        return new CachedLaunch(game, cache, grant.get("installationId"), hash);
    }

    private static boolean canonicalFile(Path path) throws IOException {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().equals(path);
    }

    private static boolean canonicalDirectory(Path path) throws IOException {
        return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().equals(path);
    }

    private static Map<String, String> readGrant(Path grant) throws IOException {
        Map<String, String> fields = readObject(readFile(grant), GRANT_FIELDS);
        if (!"1".equals(fields.get("schema")) || !fields.get("installationId").matches("[0-9a-f]{32}")
                || !fields.get("runtimeSha256").matches("[0-9a-f]{64}") || !fields.get("secret").matches("[0-9a-f]{64}"))
            throw new IOException("Invalid installation record");
        return fields;
    }

    public static void publish(Path gameDirectory, Path originJar, String action) throws IOException {
        publish(gameDirectory, originJar, action, null);
    }

    static void publish(Path gameDirectory, Path originJar, String action, CachedLaunch launch) throws IOException {
        if (!"pause".equals(action) && !"remove".equals(action)) throw new IOException("Unsupported action");
        Path game = gameDirectory.toRealPath();
        Path directory = game.resolve(CONTROL);
        Path jar = game.resolve(INSTALLED);
        Path origin = originJar.toAbsolutePath().normalize();
        if (!canonicalDirectory(game.resolve(ROOT)) || !canonicalDirectory(directory)
                || !canonicalDirectory(jar.getParent()) || !canonicalFile(jar)
                || (launch == null ? !origin.equals(jar) : !origin.equals(launch.origin())
                || !game.equals(launch.game()) || !canonicalFile(origin) || Files.isSameFile(jar, origin))) {
            throw new IOException("No matching managed installation");
        }

        Path grant = directory.resolve("control.json");
        Map<String, String> fields = readGrant(grant);
        String id = fields.get("installationId"), sha = fields.get("runtimeSha256");
        if (launch != null && (!launch.installationId().equals(id) || !launch.sha256().equals(sha)))
            throw new IOException("Installation identity changed");

        ProcessHandle process = ProcessHandle.current();
        long pid = process.pid();
        long start = process.info().startInstant().orElseThrow(() -> new IOException("No process start time")).toEpochMilli();
        try {
            if (!sha.equals(sha256(jar, () -> false))) throw new IOException("Installed JAR changed");
            if (launch != null && !sha.equals(sha256(origin, () -> false))) throw new IOException("Runtime cache changed");
            byte[] secret = HEX.parseHex(fields.get("secret"));
            String mac;
            try {
                String body = "1\n" + action + "\n" + id + "\n" + sha + "\n" + pid + "\n" + start;
                Mac signer = Mac.getInstance("HmacSHA256");
                signer.init(new SecretKeySpec(secret, "HmacSHA256"));
                mac = HEX.formatHex(signer.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
            } finally {
                Arrays.fill(secret, (byte) 0);
            }
            record Request(int schema, String action, String installationId, String runtimeSha256,
                           long pid, long startedMs, String mac) {}
            byte[] bytes = new Gson().toJson(new Request(1, action, id, sha, pid, start, mac))
                    .getBytes(StandardCharsets.UTF_8);
            if (!directory.toRealPath().equals(directory) || !fields.equals(readObject(readFile(grant), GRANT_FIELDS))) {
                throw new IOException("Installation record changed");
            }
            publishAtomically(directory, action, bytes);
        } catch (GeneralSecurityException error) {
            throw new IOException("Could not authenticate Dash request", error);
        }
    }

    private static void publishAtomically(Path directory, String action, byte[] bytes) throws IOException {
        Path destination = directory.resolve(action + ".json");
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid request location");
        }
        Path temp = Files.createTempFile(directory, action + "-", ".tmp");
        try {
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            Files.deleteIfExists(temp);
            throw failure;
        }
    }

    // Shared by the startup receipt and the independent, later Pause/Remove requests.
    static String sha256(Path jar, BooleanSupplier cancelled) throws IOException, GeneralSecurityException {
        long length = Files.size(jar);
        if (length <= 0 || length > MAX_JAR) throw new IOException("Runtime JAR size out of range");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        long total = 0;
        try (var input = Files.newInputStream(jar, LinkOption.NOFOLLOW_LINKS)) {
            int count;
            while ((count = input.read(block)) >= 0) {
                if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                total += count;
                if (total > length) throw new IOException("Runtime JAR grew");
                digest.update(block, 0, count);
            }
        }
        if (total != length) throw new IOException("Incomplete runtime JAR");
        return HEX.formatHex(digest.digest());
    }

    static String readFile(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid control file");
        ByteBuffer buffer = ByteBuffer.allocate(MAX_JSON + 1);
        try (var channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) { }
        }
        if (buffer.position() > MAX_JSON) throw new IOException("Control file exceeds limit");
        return StandardCharsets.UTF_8.newDecoder().decode(buffer.flip()).toString();
    }

    static Map<String, String> readObject(String text, Set<String> allowed) throws IOException {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_JSON) throw new IOException("JSON exceeds limit");
        Map<String, String> values = new LinkedHashMap<>();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!allowed.contains(key) || values.containsKey(key)) throw new IOException("Invalid JSON field");
                boolean numeric = key.equals("schema") || key.equals("expiresUnix") || key.equals("loaderPid");
                if (reader.peek() != (numeric ? JsonToken.NUMBER : JsonToken.STRING)) throw new IOException("Invalid JSON value");
                values.put(key, reader.nextString());
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || !values.keySet().equals(allowed)) throw new IOException("Incomplete JSON object");
        } catch (IllegalStateException error) { throw new IOException("Invalid JSON object"); }
        return values;
    }
}
