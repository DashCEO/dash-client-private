package com.dash.client.client.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HexFormat;

/** Production parser/HMAC/pipe checks; synthetic receipt tests are not Fabric initialization proof. */
public final class BridgeProtocolTest {
    private static int checks;
    private static final String SESSION = "0123456789abcdef0123456789abcdef";
    private static final String SECRET = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
    private static void require(boolean value, String detail) { checks++; if (!value) throw new AssertionError(detail); }
    private static void reject(Throwing action, String detail) throws Exception {
        boolean rejected = false;
        try { action.run(); } catch (IOException | IllegalArgumentException expected) { rejected = true; }
        require(rejected, detail);
    }
    @FunctionalInterface private interface Throwing { void run() throws Exception; }

    private static JsonObject intent(Path game, long now) {
        JsonObject value = new JsonObject();
        value.addProperty("schema", 1); value.addProperty("application", "DashClientLoader");
        value.addProperty("sessionId", SESSION); value.addProperty("pipeName", "\\\\.\\pipe\\DashClient.Runtime.v1." + SESSION);
        value.addProperty("secret", SECRET); value.addProperty("expiresUnix", now + 300);
        value.addProperty("gameDirectory", game.toString()); value.addProperty("loaderPid", ProcessHandle.current().pid());
        return value;
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("pipe")) { pipeClient(Path.of(args[1]), args.length > 2 ? args[2] : "valid"); return; }
        Path game = Path.of(args[1]).toAbsolutePath(); Files.createDirectories(game.resolve(".dash-loader")); game = game.toRealPath();
        final Path directory = game;
        long now = Instant.now().getEpochSecond();
        var original = intent(directory, now);
        var parsed = LoaderRuntimeBridge.parseIntent(original.toString(), directory, now);
        require(parsed.sessionId().equals(SESSION) && parsed.gameDirectory().equals(directory), "Valid own-directory intent");
        require(parsed.loaderPid() == ProcessHandle.current().pid(), "Preserve the actual loader process ID");
        Path file = directory.resolve(".dash-loader/launch-session.json"); Files.writeString(file, original.toString());
        require(LoaderRuntimeBridge.loadIntent(file, directory, now).equals(parsed), "Read the actual bounded file");
        reject(() -> LoaderRuntimeBridge.loadIntent(directory.resolve("elsewhere.json"), directory, now), "Never read arbitrary intent locations");
        Files.writeString(file, " ".repeat(8193));
        reject(() -> LoaderRuntimeBridge.loadIntent(file, directory, now), "Bound intent file reads");
        Files.writeString(file, original.toString());
        var expired = original.deepCopy(); expired.addProperty("expiresUnix", now - 1);
        reject(() -> LoaderRuntimeBridge.parseIntent(expired.toString(), directory, now), "Reject expired sessions");
        var future = original.deepCopy(); future.addProperty("expiresUnix", now + 601);
        reject(() -> LoaderRuntimeBridge.parseIntent(future.toString(), directory, now), "Reject excessively future sessions");
        var dead = original.deepCopy(); dead.addProperty("loaderPid", Integer.MAX_VALUE);
        reject(() -> LoaderRuntimeBridge.parseIntent(dead.toString(), directory, now), "Reject unavailable loader process");
        var zero = original.deepCopy(); zero.addProperty("loaderPid", 0);
        reject(() -> LoaderRuntimeBridge.parseIntent(zero.toString(), directory, now), "Reject invalid loader process");
        var wrongGame = original.deepCopy(); wrongGame.addProperty("gameDirectory", directory.getParent().toString());
        reject(() -> LoaderRuntimeBridge.parseIntent(wrongGame.toString(), directory, now), "Reject a different game directory");
        var wrongPipe = original.deepCopy(); wrongPipe.addProperty("pipeName", "\\\\.\\pipe\\OtherApplication");
        reject(() -> LoaderRuntimeBridge.parseIntent(wrongPipe.toString(), directory, now), "Reject unrelated pipes");
        var wrongSession = original.deepCopy(); wrongSession.addProperty("sessionId", "ABCDEF".repeat(6));
        reject(() -> LoaderRuntimeBridge.parseIntent(wrongSession.toString(), directory, now), "Reject invalid session ID");
        var wrongSecret = original.deepCopy(); wrongSecret.addProperty("secret", "f".repeat(63));
        reject(() -> LoaderRuntimeBridge.parseIntent(wrongSecret.toString(), directory, now), "Require full 32-byte key");
        var wrongApplication = original.deepCopy(); wrongApplication.addProperty("application", "OtherLoader");
        reject(() -> LoaderRuntimeBridge.parseIntent(wrongApplication.toString(), directory, now), "Require application identity");
        var stringSchema = original.deepCopy(); stringSchema.addProperty("schema", "1");
        reject(() -> LoaderRuntimeBridge.parseIntent(stringSchema.toString(), directory, now), "Require numeric schema");
        var fraction = original.deepCopy(); fraction.addProperty("loaderPid", 1.1);
        reject(() -> LoaderRuntimeBridge.parseIntent(fraction.toString(), directory, now), "Reject fractional process IDs");
        var extra = original.deepCopy(); extra.addProperty("command", "must-never-run");
        reject(() -> LoaderRuntimeBridge.parseIntent(extra.toString(), directory, now), "Reject unsupported command fields");
        reject(() -> LoaderRuntimeBridge.parseIntent(original.toString().replaceFirst("\\{", "{\"schema\":1,"), directory, now), "Reject duplicate fields");
        reject(() -> LoaderRuntimeBridge.parseIntent(original + "{}", directory, now), "Reject trailing JSON");
        byte[] key = HexFormat.of().parseHex(SECRET);
        String payload = "eyJzY2hlbWEiOjF9", challenge = "ab".repeat(32);
        String mac = LoaderRuntimeBridge.calculateMac(key, challenge, payload);
        require(mac.equals("5c27d265fc66192650d8dd75409189cf50d5ed936149f141194940f15ef9e554"), "Match independent .NET HMAC-SHA256 golden vector");
        require(!mac.equals(LoaderRuntimeBridge.calculateMac(key, "ac".repeat(32), payload)), "Challenge changes authenticate differently");
        require(!mac.equals(LoaderRuntimeBridge.calculateMac(key, challenge, payload + "A")), "Payload changes authenticate differently");
        System.out.println("LoaderRuntimeBridge: " + checks + " assertions passed");
    }

    private static void pipeClient(Path intentFile, String mode) throws Exception {
        boolean expectReject = !mode.equals("valid");
        var json = JsonParser.parseString(Files.readString(intentFile)).getAsJsonObject();
        Path game = Path.of(json.get("gameDirectory").getAsString()).toRealPath();
        var data = LoaderRuntimeBridge.loadIntent(intentFile.toAbsolutePath(), game, Instant.now().getEpochSecond());
        var receipt = new LoaderRuntimeBridge.Receipt(1, data.sessionId(), ProcessHandle.current().pid(), game.toString(),
                "1.21.11", "0.19.5", "protocol-test-only", "a".repeat(64), Runtime.version().feature(), "x64", true);
        if (mode.equals("blocked")) {
            var cancel = new Thread(() -> {
                try {
                    Thread.sleep(300);
                    var close = LoaderRuntimeBridge.class.getDeclaredMethod("closePipe"); close.setAccessible(true); close.invoke(null);
                } catch (Exception failure) { throw new RuntimeException(failure); }
            }, "Fixture-Pipe-Cancel");
            cancel.setDaemon(true); cancel.start();
        }
        boolean rejected = false;
        try { LoaderRuntimeBridge.exchange(data, receipt, HexFormat.of().parseHex(data.secret())); }
        catch (IOException expected) { rejected = true; }
        require(rejected == expectReject, "Pipe challenge acceptance/rejection");
        System.out.println(expectReject ? "Invalid/blocked challenge rejected" : "Production pipe exchange sent synthetic test receipt");
    }
}
