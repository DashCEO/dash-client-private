package validation;

import com.dash.client.client.runtime.LoaderRuntimeBridge;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Test-only Fabric entry point. Never distributed or installed in an existing profile. */
public final class CachedProbe implements ClientModInitializer {
    private static boolean marker(Path file, String id) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.readString(file).equals(id);
    }

    private static void await(Path game, String id, String gate, long deadline) throws Exception {
        while (!marker(game.resolve(gate), id)) {
            if (System.nanoTime() >= deadline) throw new IOException("QA timeout");
            Thread.sleep(100);
        }
        if (!marker(game.resolve("control-qa"), id)) throw new IOException("Missing QA marker");
    }

    @Override public void onInitializeClient() {
        String id = System.getProperty("dash.qa.cached", "");
        if (!id.matches("[a-f0-9]{32}")) return;
        Thread worker = new Thread(() -> {
            try {
                var loader = FabricLoader.getInstance();
                Path game = loader.getGameDir().toRealPath();
                if (!game.equals(Path.of(".").toRealPath()) || !game.endsWith("Minecraft-instance")
                        || !game.getParent().getFileName().toString().matches("actual-release-[0-9]+")
                        || !game.getParent().getParent().endsWith("dash-cached-" + id)
                        || !marker(game.resolve("control-qa"), id)) throw new IOException("Not a QA fixture");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
                await(game, id, "pause-qa", deadline);
                for (int n = 0; n < 100 && !LoaderRuntimeBridge.usesSessionCache(); n++) Thread.sleep(50);
                Path origin = loader.getModContainer("dash-client").orElseThrow().getOrigin().getPaths().getFirst().toRealPath();
                if (!LoaderRuntimeBridge.usesSessionCache() || !origin.startsWith(game.getParent().resolve("Loader/cache"))
                        || Files.isSameFile(origin, game.resolve("mods/dash-client.jar")))
                    throw new IOException("Unexpected live mod origin");
                LoaderRuntimeBridge.notifyPaused();
                await(game, id, "confirm-qa", deadline);
                if (!LoaderRuntimeBridge.requestRemoval().get(15, TimeUnit.SECONDS))
                    throw new IOException("Remove not queued");
                await(game, id, "verify-qa", deadline);
                if (!LoaderRuntimeBridge.installationRemoved().get(15, TimeUnit.SECONDS)
                        || !Files.isRegularFile(origin) || !loader.isModLoaded("fabric-api"))
                    throw new IOException("Removal or live mod check failed");
                Files.writeString(game.resolve("verified-qa"), id, StandardOpenOption.CREATE_NEW);
            } catch (Exception failure) {
                System.err.println("CachedProbe failure: " + failure.getClass().getSimpleName());
            }
        }, "Dash cached release QA");
        worker.setDaemon(true);
        worker.start();
    }
}
