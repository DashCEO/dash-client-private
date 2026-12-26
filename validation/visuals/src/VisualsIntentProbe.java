package com.dash.client.client.runtime;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.UUID;

/** Verify the private Visuals mailbox and pipe identity without launching a game or opening a pipe. */
public final class VisualsIntentProbe {
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }

    private static void reject(Path intent, Path game, String reason) throws Exception {
        try {
            LoaderRuntimeBridge.loadIntent(intent, game, 1);
            throw new AssertionError("Accepted " + reason);
        } catch (IOException expected) {
            System.out.println("VISUALS INTENT PASS rejected " + reason);
        }
    }

    public static void main(String[] args) throws Exception {
        Path game = Path.of("").toRealPath();
        if (!game.getFileName().toString().startsWith("visuals-cache-test-")) throw new IOException("Wrong QA folder");
        Path marker = game.resolve(".dash-visuals/.dash-loader/launch-session.json");
        String session = id();
        String pipe = "\\\\.\\pipe\\DashVisuals.Runtime.v1." + session;
        String payload = new Gson().toJson(Map.of("schema", 1, "application", "DashVisualsLoader",
                "sessionId", session, "pipeName", pipe, "secret", id() + id(), "expiresUnix", 301,
                "gameDirectory", game.toString(), "loaderPid", ProcessHandle.current().pid()));
        Files.writeString(marker, payload, StandardOpenOption.CREATE_NEW);
        var intent = LoaderRuntimeBridge.loadIntent(marker, game, 1);
        if (!game.equals(intent.gameDirectory()) || !pipe.equals(intent.pipeName())) throw new AssertionError("Wrong game or pipe");
        System.out.println("VISUALS INTENT PASS base game path and private session");
        reject(marker, game.resolve(".dash-visuals"), "nested game directory");
        reject(Files.writeString(game.resolve(".dash-loader/launch-session.json"), payload, StandardOpenOption.CREATE_NEW),
                game, "shared mailbox");
        reject(Files.writeString(marker, payload.replace("DashVisualsLoader", "DashClientLoader")), game, "full launcher");
        reject(Files.writeString(marker, payload.replace("DashVisuals.Runtime", "DashClient.Runtime")), game, "full pipe");
    }
}
