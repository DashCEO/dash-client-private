package com.dash.client.client.runtime;

import com.google.gson.Gson;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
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
    private static final int MAX_JSON = 8192;
    private static final long MAX_JAR = 512L * 1024 * 1024;
    private static final HexFormat HEX = HexFormat.of();
    private static final Set<String> GRANT_FIELDS = Set.of("schema", "installationId", "runtimeSha256", "secret");

    private LoaderControl() {}

    public static void publish(Path gameDirectory, Path originJar, String action) throws IOException {
        if (!"pause".equals(action) && !"remove".equals(action)) throw new IOException("Unsupported action");
        Path game = gameDirectory.toRealPath();
        Path directory = game.resolve(".dash-loader");
        Path jar = game.resolve("mods/dash-client.jar");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !directory.toRealPath().equals(directory)
                || !originJar.toAbsolutePath().normalize().equals(jar)
                || !Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS) || !jar.toRealPath().equals(jar)) {
            throw new IOException("No matching managed installation");
        }

        Path grant = directory.resolve("control.json");
        Map<String, String> fields = readObject(readFile(grant), GRANT_FIELDS);
        String id = fields.get("installationId"), sha = fields.get("runtimeSha256");
        if (!"1".equals(fields.get("schema")) || !id.matches("[0-9a-f]{32}")
                || !sha.matches("[0-9a-f]{64}") || !fields.get("secret").matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid installation record");
        }

        ProcessHandle process = ProcessHandle.current();
        long pid = process.pid();
        long start = process.info().startInstant().orElseThrow(() -> new IOException("No process start time")).toEpochMilli();
        try {
            if (!sha.equals(sha256(jar, () -> false))) throw new IOException("Installed JAR changed");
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
