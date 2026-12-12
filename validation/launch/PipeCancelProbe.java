import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class PipeCancelProbe {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        try {
            if (args[1].equals("async")) {
                try (var channel = AsynchronousFileChannel.open(Path.of(args[0]), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    var pending = channel.read(ByteBuffer.allocate(1), 0);
                    try { pending.get(300, TimeUnit.MILLISECONDS); }
                    catch (TimeoutException expected) { pending.cancel(true); System.out.println("async cancellation returned"); }
                }
            } else {
                try (var file = new RandomAccessFile(args[0], "rw")) {
                    var channel = file.getChannel();
                    Thread reading = Thread.currentThread();
                    Thread cancel = new Thread(() -> {
                        try {
                            Thread.sleep(300);
                            if (args[1].equals("interrupt")) reading.interrupt(); else channel.close();
                            System.out.println("channel cancellation returned");
                        } catch (Exception error) { System.out.println(error.getClass().getName()); }
                    });
                    cancel.setDaemon(true); cancel.start();
                    channel.read(ByteBuffer.allocate(1));
                }
            }
        } catch (Exception error) { System.out.println("read aborted: " + error.getClass().getName()); }
        System.out.println("elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }
}
