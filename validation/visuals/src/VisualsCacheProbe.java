package com.dash.client.client.runtime;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** Run in a fresh disposable directory or a signed Loader switch fixture, never in a user profile. */
public final class VisualsCacheProbe {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }

    private static void reject(Path game, Path jar, String session, String version, String hash, String reason)
            throws Exception {
        try {
            LoaderControl.verifyCachedLaunch(game, jar, session, version, hash, () -> false);
            throw new AssertionError("Accepted " + reason);
        } catch (IOException expected) {
            System.out.println("VISUALS CACHE PASS rejected " + reason);
        }
    }

    public static void main(String[] args) throws Exception {
        Path game = Path.of("").toRealPath();
        Path runtime = Path.of(LoaderControl.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        String hash = LoaderControl.sha256(runtime, () -> false);
        String version = args[0];
        boolean nativeGrant = args.length == 2 && "--native".equals(args[1]);
        Path installed = game.resolve(".dash-visuals/mods/dash-visuals.jar");
        Path control = game.resolve(".dash-visuals/.dash-loader");
        Path source;
        if (nativeGrant) {
            require(game.endsWith("Fabric game") && game.getParent().getFileName().toString().matches("switch-[0-9]+-[0-9]+"),
                    "Only native QA fixtures can be used");
            source = game.getParent().resolve("data");
            require(Files.isDirectory(control, LinkOption.NOFOLLOW_LINKS), "Missing native grant folder");
            require(hash.equals(LoaderControl.sha256(installed, () -> false)), "Wrong edition installed");
        } else {
            require(game.getFileName().toString().startsWith("visuals-cache-test-"), "Wrong QA folder");
            Files.createDirectory(game.resolve(".dash-visuals"));
            Files.createDirectory(control);
            Files.createDirectory(installed.getParent());
            Files.copy(runtime, installed);
            Files.createDirectory(game.resolve("mods"));
            Files.writeString(game.resolve("mods/dash-client.jar"), "Keep the full edition", StandardOpenOption.CREATE_NEW);
            Files.createDirectory(game.resolve(".dash-loader"));
            Files.writeString(game.resolve(".dash-loader/control.json"), "client grant", StandardOpenOption.CREATE_NEW);
            Files.writeString(game.resolve(".dash-loader/remove.json"), "client removal", StandardOpenOption.CREATE_NEW);
            source = Files.createDirectory(game.resolve("QA тест"));
            Files.writeString(control.resolve("control.json"),
                    "{\"schema\":1,\"installationId\":\"" + id() + "\",\"runtimeSha256\":\"" + hash +
                    "\",\"secret\":\"" + id() + id() + "\"}", StandardOpenOption.CREATE_NEW);
        }
        Path cache = source.resolve("visuals/cache").resolve(hash).resolve("dash-visuals-" + version + ".jar");
        if (!nativeGrant) {
            Files.createDirectories(cache.getParent());
            Files.copy(runtime, cache);
        }
        require(hash.equals(LoaderControl.sha256(cache, () -> false)), "Unexpected cache contents");
        String session = id();
        String relative = ".dash-visuals/.dash-loader/fabric-" + session;
        Path folder = Files.createDirectory(game.resolve(relative));
        Path list = folder.resolve("mods.txt");
        try {
            Files.writeString(list, cache + "\r\n", StandardOpenOption.CREATE_NEW);
            System.setProperty("fabric.modsFolder", relative);
            System.setProperty("fabric.addMods", "@" + relative + "/mods.txt");
            var launch = LoaderControl.verifyCachedLaunch(game, cache, session, version, hash, () -> false);
            require(launch != null && hash.equals(launch.sha256()) && launch.origin().equals(cache)
                    && launch.installationId().equals(JsonParser.parseString(LoaderControl.readFile(control.resolve("control.json")))
                    .getAsJsonObject().get("installationId").getAsString()), "Unexpected launch identity");
            System.out.println("VISUALS CACHE PASS " + (nativeGrant ? "native C++ grant" : "isolated grant") + " " + hash);
            reject(game, installed, session, version, hash, "installed file as cache");
            reject(game, cache, session, "0.0.0", hash, "wrong version");
            if (!nativeGrant) {
                System.setProperty("fabric.modsFolder", ".dash-loader/fabric-" + session);
                System.setProperty("fabric.addMods", "@.dash-loader/fabric-" + session + "/mods.txt");
                reject(game, cache, session, version, hash, "full edition session");
                System.setProperty("fabric.modsFolder", ".dash-visuals/mods");
                System.clearProperty("fabric.addMods");
                reject(game, installed, session, version, hash, "manual override of an automatic launch");
                require(LoaderControl.verifyCachedLaunch(game, installed, id(), version, hash, () -> false) == null,
                        "Manual DashVisuals origin not accepted");
                reject(game, game.resolve("mods/dash-client.jar"), id(), version, hash, "manual client origin");
                System.setProperty("fabric.modsFolder", relative);
                System.setProperty("fabric.addMods", "@" + relative + "/mods.txt");
                LoaderControl.publish(game, installed, "pause");
                LoaderControl.publish(game, cache, "remove", launch);
                for (String action : new String[] {"pause", "remove"}) {
                    var body = JsonParser.parseString(Files.readString(control.resolve(action + ".json"))).getAsJsonObject();
                    require(body.get("action").getAsString().equals(action)
                            && body.get("runtimeSha256").getAsString().equals(hash)
                            && body.get("installationId").getAsString().equals(launch.installationId()),
                            "Wrong Visuals request");
                }
                require(Files.notExists(game.resolve(".dash-loader/pause.json"))
                        && Files.readString(game.resolve(".dash-loader/remove.json")).equals("client removal")
                        && Files.readString(game.resolve(".dash-loader/control.json")).equals("client grant")
                        && Files.readString(game.resolve("mods/dash-client.jar")).equals("Keep the full edition"),
                        "Unexpected changes in DashClient");
                System.out.println("VISUALS CACHE PASS independent manual launch, Pause and Remove");
                Path full = source.resolve("cache").resolve(hash).resolve("dash-client-" + version + ".jar");
                Files.createDirectories(full.getParent());
                Files.copy(runtime, full);
                Files.writeString(list, full + "\n");
                reject(game, full, session, version, hash, "full edition cache");
                reject(game, cache, session, version, hash, "wrong list origin");
                Files.writeString(list, cache + "\n");
                Files.writeString(installed, "changed", StandardOpenOption.APPEND);
                reject(game, cache, session, version, hash, "changed installed file");
            }
        } finally {
            Files.deleteIfExists(list);
            Files.delete(folder);
        }
    }
}
