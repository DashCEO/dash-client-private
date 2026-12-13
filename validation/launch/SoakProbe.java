package validation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.concurrent.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Offline 1.21.11 integration fixture only. Uses the production intermediary names,
 * including the real pause manager, removal confirmation and Minecraft event loop. */
public final class SoakProbe implements ClientModInitializer {
    private static final String DASH = "com.dash.client.client.";
    private static final String MC = "net.minecraft.class_";
    private Path game;
    private String id;
    private Object client;
    private Class<?> mc;
    private static void check(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what);
    }
    private static Field field(Class<?> k, String name) throws Exception {
        var f = k.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private <T> T render(Callable<T> body) throws Exception {
        var task = new FutureTask<>(body);
        ((Executor) client).execute(task);
        return task.get(35, TimeUnit.SECONDS);
    }
    private void mark(String name, String value) throws Exception {
        Files.writeString(game.resolve(name + "-qa"), value, StandardOpenOption.CREATE_NEW);
    }
    private Object screen() throws Exception { return field(mc, "field_1755").get(client); }
    private boolean paused() throws Exception {
        return (boolean) Class.forName(DASH + "SaveMode").getMethod("isPaused").invoke(null);
    }
    private void await(Callable<Boolean> condition, int timeout, String message) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        while (!condition.call()) {
            check(System.nanoTime() < end, message);
            Thread.sleep(200);
        }
    }
    private boolean inWorld() throws Exception {
        return field(mc,"field_1687").get(client) != null && field(mc,"field_1724").get(client) != null;
    }
    private void enterPause(boolean remove) throws Exception {
        Object dialog = render(() -> {
            var pause = Class.forName(DASH + "PauseManager").getDeclaredMethod("pause", mc);
            pause.setAccessible(true);
            pause.invoke(null, client);
            check(paused() && screen().getClass().getName().equals(DASH + "DashPauseScreen"), "pause UI");
            return screen();
        });
        if (remove) {
            render(() -> {
                var confirm = dialog.getClass().getDeclaredMethod("confirmRemoval");
                confirm.setAccessible(true);
                confirm.invoke(dialog);
                return null;
            });
            Thread.sleep(500);
            render(() -> {
                var button = field(Class.forName(MC + "410"), "field_61002").get(screen());
                var event = Class.forName(MC + "11908");
                Class.forName(MC + "4264").getMethod("method_25306", Class.forName(MC + "11907"))
                    .invoke(button, event.getConstructor(int.class,int.class,int.class).newInstance(257,0,0));
                return null;
            });
            await(() -> render(() -> "REMOVED".equals(field(dialog.getClass(),"status").get(dialog).toString())),
                    30, "UI failed to acknowledge removal");
            check(Files.notExists(game.resolve("mods/dash-client.jar")), "still installed");
        }
        render(() -> {
            check(screen() == dialog && paused(), "lost pause");
            Class.forName(MC + "437").getMethod("method_25419").invoke(dialog);
            return null;
        });
    }
    private void run() throws Exception {
        var loader = FabricLoader.getInstance();
        game = loader.getGameDir().toRealPath();
        check(game.equals(Path.of("").toRealPath()) && game.endsWith("Minecraft-instance")
                && game.getParent().getFileName().toString().matches("actual-release-[0-9]+")
                && game.getParent().getParent().endsWith("dash-cached-" + id)
                && Files.readString(game.resolve("control-qa")).equals(id), "isolated test only");
        String mode = System.getProperty("dash.qa.scenario");
        boolean vanilla = mode.equals("noDash") || mode.equals("restart"), remove = mode.startsWith("remove");
        boolean focus = Boolean.getBoolean("dash.qa.focus");
        int duration = Integer.getInteger("dash.qa.seconds", 300);
        check(duration >= 10 && duration <= 1800 && loader.isModLoaded("dash-client") != vanilla, "bad setup");
        mc = Class.forName(MC + "310");
        client = mc.getMethod("method_1551").invoke(null);
        await(() -> render(() -> Class.forName(MC+"442").isInstance(screen())), 55, "waiting for title");
        Thread.sleep(2000);
        render(() -> {
            var flows = mc.getMethod("method_41735").invoke(client);
            flows.getClass().getMethod("method_57784",String.class,Runnable.class).invoke(flows,"DashQA",
                    (Runnable) () -> { throw new IllegalStateException("Cannot open QA world"); });
            return null;
        });
        await(() -> render(this::inWorld),120,"offline world unavailable");
        Thread.sleep(3500);
        check(render(this::inWorld), "world did not stay loaded");
        if (mode.equals("restart")) {
            check(Files.notExists(game.resolve("mods/dash-client.jar")), "unexpected reinstall");
            mark("restarted", id);
            render(() -> { mc.getMethod("method_1592").invoke(client); return null; });
            return;
        }
        if (!vanilla) {
            check((boolean)Class.forName(DASH+"runtime.LoaderRuntimeBridge").getMethod("usesSessionCache").invoke(null), "no receipt");
            enterPause(remove);
        }
        Path config = game.resolve("config");
        if (!mode.equals("removeKeep")) {
            check(Files.isDirectory(config, LinkOption.NOFOLLOW_LINKS)
                    && Files.readString(config.resolve("fixture-check")).equals(id), "config scope");
            // Reversible absence, same path semantics as a removed folder, no deletion.
            Files.move(config,game.resolve("preserved-config"), StandardCopyOption.ATOMIC_MOVE);
            check(Files.notExists(config), "config remains");
        }
        mark("ready",mode);
        var gl = Class.forName("org.lwjgl.glfw.GLFW");
        long win = render(() -> (long) gl.getMethod("glfwGetCurrentContext").invoke(null));
        check(win != 0, "missing OpenGL context");
        Method active = mc.getMethod("method_1569");
        int losses=0, gains=0, cycles=0, samples=0;
        boolean before=render(() -> (boolean)active.invoke(client));
        boolean minimized=false;
        long start=System.nanoTime();
        long next=2;
        do {
            final long elapsed=TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-start);
            if (focus && elapsed >= next && (minimized || elapsed < duration - 5)) {
                String action = minimized ? "glfwRestoreWindow" : "glfwIconifyWindow";
                render(() -> { gl.getMethod(action, long.class).invoke(null,win); return null; });
                minimized = !minimized;
                if (!minimized) cycles++;
                next=elapsed+(minimized?2:9);
            }
            boolean current = render(() -> {
                check(inWorld() && (vanilla || paused()), "lost world or pause");
                check((long)gl.getMethod("glfwGetCurrentContext").invoke(null)==win, "lost GL context");
                return (boolean)active.invoke(client);
            });
            if (before!=current) { if(current) gains++; else losses++; }
            before=current;
            samples++;
            if (samples % 50 == 1) System.out.println("DASH_QA seconds="+elapsed+" cycles="+cycles+" lost="+losses+" gained="+gains);
            Thread.sleep(300);
        } while (System.nanoTime()-start < TimeUnit.SECONDS.toNanos(duration));
        if (focus) check(losses > 0 && gains > 0, "focus transitions not observed");
        String result=mode+" seconds="+TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-start)
                +" samples="+samples+" cycles="+cycles+" lost="+losses+" gained="+gains+" configExists="+Files.exists(config);
        mark("survived", result);
        render(() -> { mc.getMethod("method_1592").invoke(client); return null; });
    }
    @Override public void onInitializeClient() {
        id = System.getProperty("dash.qa.cached","");
        if (!id.matches("[a-f0-9]{32}")) return;
        var thread = new Thread(() -> {
            try { run(); }
            catch (Throwable ex) {
                ex.printStackTrace(System.err);
                if (client != null) try { mark("failed",ex.getClass().getName()); } catch(Exception ignored) {}
            }
        },"Dash isolated world QA");
        thread.setDaemon(true);
        thread.start();
    }
}
