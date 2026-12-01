package com.dash.client.client;

import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** Windows' built-in MPEG audio driver. Keep each open device on its opening thread. */
final class PlaylistWindowsAudio implements AutoCloseable {
    private static final AtomicInteger NEXT_ALIAS = new AtomicInteger();
    private final String alias;

    static boolean isAvailable() { return Platform.isWindows() && Driver.API != null; }

    static PlaylistWindowsAudio open(Path path) throws IOException {
        if (!isAvailable()) throw new IOException("Windows MPEG audio is unavailable");
        String name = path.toString();
        if (name.contains("\"") || name.contains("\r") || name.contains("\n")) throw new IOException("Invalid media path");
        String alias = "dashplaylist" + Integer.toUnsignedString(NEXT_ALIAS.incrementAndGet());
        command("open \"" + name + "\" type mpegvideo alias " + alias);
        try {
            command("set " + alias + " time format milliseconds");
        } catch (IOException exception) {
            command("close " + alias);
            throw exception;
        }
        return new PlaylistWindowsAudio(alias);
    }

    private PlaylistWindowsAudio(String alias) { this.alias = alias; }

    double duration() throws IOException { return milliseconds("length") / 1000.0; }
    double position() throws IOException { return milliseconds("position") / 1000.0; }

    void play(double from) throws IOException {
        command("play " + alias + " from " + Math.max(0, Math.round(from * 1000)));
    }

    boolean isPlaying() throws IOException { return command("status " + alias + " mode").equalsIgnoreCase("playing"); }

    void setVolume(int gain) throws IOException {
        command("setaudio " + alias + " volume to " + Math.clamp(gain, 0, 1000));
    }

    private long milliseconds(String item) throws IOException {
        String output = command("status " + alias + ' ' + item);
        try {
            return Long.parseLong(output);
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid Windows MPEG audio time", exception);
        }
    }

    @Override public void close() throws IOException { command("close " + alias); }

    private static String command(String command) throws IOException {
        char[] response = new char[256];
        int error = Driver.API.mciSendStringW(new WString(command), response, response.length, Pointer.NULL);
        if (error != 0) throw new IOException("Windows MPEG audio error " + error);
        return Native.toString(response).strip();
    }

    private static final class Driver {
        private static final WinMm API = load();

        private static WinMm load() {
            try {
                return Native.load("winmm", WinMm.class);
            } catch (LinkageError | RuntimeException ignored) {
                return null;
            }
        }
    }

    public interface WinMm extends StdCallLibrary {
        int mciSendStringW(WString command, char[] output, int length, Pointer callback);
    }
}
