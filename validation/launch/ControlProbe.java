import com.dash.client.client.runtime.LoaderControl;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Standalone process for the native integration fixture. Never run inside a real instance. */
public final class ControlProbe {
    private static void requireFixture(Path game) throws IOException {
        if (!Files.isRegularFile(game.resolve("control-qa"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing QA marker");
        }
    }

    private static void await(Path game, String signal, long deadline) throws Exception {
        Path marker = game.resolve(signal);
        while (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            if (System.nanoTime() >= deadline) throw new IOException("QA timeout");
            Thread.sleep(100);
        }
        requireFixture(game);
    }

    public static void main(String[] args) {
        try {
            if (args.length != 1 || !Path.of(args[0]).isAbsolute()) throw new IOException("Expected absolute fixture path");
            Path game = Path.of(args[0]).toRealPath();
            requireFixture(game);
            Path jar = game.resolve("mods/dash-client.jar");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            LoaderControl.publish(game, jar, "pause");
            System.out.println("pause queued");
            await(game, "confirm-qa", deadline);
            LoaderControl.publish(game, jar, "remove");
            System.out.println("remove queued");
            await(game, "exit-qa", deadline);
            System.out.println("probe exiting");
        } catch (Exception failure) {
            System.err.println("Control fixture failed (" + failure.getClass().getSimpleName() + ")");
            System.exit(1);
        }
    }
}
