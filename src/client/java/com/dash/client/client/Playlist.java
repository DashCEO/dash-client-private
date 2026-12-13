package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

/** Local music state. Commands and published playlist changes run on the client thread. */
final class Playlist {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_TRACKS = 512;
    private static final float DEFAULT_VOLUME = .72F;
    private static final int RATE = 44_100;
    private static final int PCM_FRAME_BYTES = 4;
    private static final int CHUNK_BYTES = 4096;
    private static final AudioFormat PCM = new AudioFormat(RATE, 16, 2, true, false);
    private static final Pattern DURATION = Pattern.compile("(?m)^\\s*Duration: (\\d+):(\\d{2}):(\\d{2}(?:\\.\\d+)?)");
    private static final Pattern AUDIO = Pattern.compile("(?m)^\\s*Stream #.*: Audio:");
    private static final ExecutorService AUDIO_WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Dash playlist audio").factory());
    private static final List<Track> tracks = new ArrayList<>();
    private static final List<Track> readOnlyTracks = Collections.unmodifiableList(tracks);
    private static volatile float volume = DEFAULT_VOLUME;
    private static boolean loaded;
    private static Path configuredFfmpeg;
    private static Path ffmpeg;
    private static Track current;
    private static double position;
    private static AudioPlayback playback;
    private static ImportBatch importing;
    private static String status = "";

    private Playlist() {}

    record Track(Path source, Path audio, String title, double duration) {}

    static void load() {
        if (loaded) return;
        loaded = true;
        Properties file = new Properties();
        try {
            if (Files.isRegularFile(settings())) {
                try (InputStream input = Files.newInputStream(settings())) {
                    file.load(input);
                }
                String command = file.getProperty("ffmpeg", "");
                if (!command.isBlank()) configuredFfmpeg = pathOrNull(command);
                volume = (float) clampUnit(number(file.getProperty("volume"), DEFAULT_VOLUME));
                int count = (int) Math.clamp(number(file.getProperty("count"), 0), 0, MAX_TRACKS);
                for (int i = 0; i < count; i++) {
                    String prefix = "track." + i + '.';
                    Path source = pathOrNull(file.getProperty(prefix + "source"));
                    Path audio = pathOrNull(file.getProperty(prefix + "audio"));
                    double duration = number(file.getProperty(prefix + "duration"), 0);
                    if (source != null && audio != null && duration > 0) {
                        tracks.add(new Track(source, audio, title(source), duration));
                    }
                }
            }
        } catch (IOException | IllegalArgumentException exception) {
            status = text("Не вдалося прочитати плейлист.", "Не удалось прочитать плейлист.", "Could not read the playlist.");
            LOGGER.warn("Could not load Dash playlist", exception);
        }
        ffmpeg = isFfmpeg(configuredFfmpeg) ? configuredFfmpeg : findFfmpeg();
    }

    static List<Track> tracks() { return readOnlyTracks; }
    static Track current() { return current; }
    static float volume() { return volume; }
    static boolean isPlaying() { return playback != null; }
    static boolean isImporting() { return importing != null; }
    static boolean hasFfmpeg() { return ffmpeg != null; }
    static boolean hasNativeAudio() { return PlaylistWindowsAudio.isAvailable(); }

    static String status() {
        if (importing != null) return text("Імпорт аудіо…", "Импорт аудио…", "Importing audio…");
        return status;
    }

    static double position() { return playback == null ? position : playback.position; }

    static void setVolume(double value) { volume = (float) clampUnit(value); }

    static void saveVolume() { saveOrReport(); }

    static void setFfmpeg(Path executable) {
        if (SaveMode.isPaused()) return;
        Path candidate = executable.toAbsolutePath().normalize();
        if (!isFfmpeg(candidate)) {
            status = text("Вибери файл ffmpeg або ffmpeg.exe.", "Выбери файл ffmpeg или ffmpeg.exe.", "Select ffmpeg or ffmpeg.exe.");
            return;
        }
        configuredFfmpeg = candidate;
        ffmpeg = candidate;
        status = text("Шлях FFmpeg збережено.", "Путь FFmpeg сохранён.", "FFmpeg path saved.");
        saveOrReport();
    }

    static void importFiles(Minecraft client, List<Path> files) {
        load();
        if (files.isEmpty() || SaveMode.isPaused() || importing != null) return;
        if (ffmpeg == null && !hasNativeAudio()) {
            status = ffmpegMissing();
            return;
        }
        List<Path> inputs = new ArrayList<>();
        Set<Path> unique = new HashSet<>();
        for (Track track : tracks) unique.add(track.source());
        for (Path file : files) {
            if (inputs.size() + tracks.size() >= MAX_TRACKS) break;
            Path source = file.toAbsolutePath().normalize();
            if (unique.add(source) && (isMp3(source) || isMp4(source))) inputs.add(source);
        }
        if (inputs.isEmpty()) {
            status = text("Додай новий MP3 або MP4.", "Добавь новый MP3 или MP4.", "Add a new MP3 or MP4 file.");
            return;
        }
        ImportBatch batch = new ImportBatch(client, ffmpeg, List.copyOf(inputs));
        importing = batch;
        Thread.ofPlatform().daemon().name("Dash playlist import").start(batch);
    }

    static void toggle(Minecraft client, Track choice) {
        if (SaveMode.isPaused() || choice == null) return;
        if (choice.equals(current) && isPlaying()) {
            pausePlayback();
        } else {
            start(client, choice, choice.equals(current) ? position : 0);
        }
    }

    static Track skip(Minecraft client, Track selection, int direction) {
        if (SaveMode.isPaused() || tracks.isEmpty()) return null;
        int index = tracks.indexOf(current != null ? current : selection);
        int next = index < 0 ? (direction > 0 ? 0 : tracks.size() - 1)
                : Math.floorMod(index + direction, tracks.size());
        Track target = tracks.get(next);
        start(client, target, 0);
        return target;
    }

    static void seek(Minecraft client, double fraction) {
        if (SaveMode.isPaused() || current == null) return;
        double newPosition = Math.min(current.duration() * clampUnit(fraction), Math.max(0, current.duration() - .02));
        if (isPlaying()) start(client, current, newPosition);
        else position = newPosition;
    }

    static void stop() {
        if (playback != null) playback.cancel();
        playback = null;
        position = 0;
    }

    static void pauseForDash() {
        stop();
        if (importing != null) importing.cancel();
        importing = null;
    }

    static void shutdown() {
        pauseForDash();
        AUDIO_WORKER.shutdownNow();
    }

    static boolean reorder(Track track, int direction) {
        int from = tracks.indexOf(track);
        int to = from + direction;
        if (SaveMode.isPaused() || from < 0 || to < 0 || to >= tracks.size()) return false;
        Collections.swap(tracks, from, to);
        if (saveOrReport()) return true;
        Collections.swap(tracks, to, from);
        return false;
    }

    static boolean remove(Track track) {
        int index = tracks.indexOf(track);
        if (SaveMode.isPaused() || index < 0) return false;
        tracks.remove(index);
        if (!saveOrReport()) {
            tracks.add(index, track);
            return false;
        }
        if (track.equals(current)) {
            stop();
            current = null;
        }
        AUDIO_WORKER.execute(() -> deleteConverted(track));
        return true;
    }

    private static void pausePlayback() {
        position = position();
        if (playback != null) playback.cancel();
        playback = null;
    }

    private static void start(Minecraft client, Track track, double from) {
        if (!tracks.contains(track)) return;
        if (ffmpeg == null && !hasNativeAudio()) {
            status = ffmpegMissing();
            return;
        }
        if (!Files.isRegularFile(track.audio())) {
            status = text("Аудіофайл переміщено або видалено.", "Аудиофайл перемещён или удалён.", "The audio file was moved or removed.");
            return;
        }
        if (playback != null) playback.cancel();
        current = track;
        position = from;
        status = "";
        playback = new AudioPlayback(client, ffmpeg, track, from);
        AUDIO_WORKER.execute(playback);
    }

    private static Path settings() { return folder().resolve("playlist.properties"); }
    private static Path folder() { return FabricLoader.getInstance().getConfigDir().resolve("dash-playlist"); }
    private static Path conversions() throws IOException {
        Path root = DashConfigSession.fileForSave("dash-playlist");
        if (root == null) throw new IOException("Playlist directory unavailable after pause");
        return root.resolve("converted").toAbsolutePath().normalize();
    }

    private static boolean saveOrReport() {
        if (SaveMode.isPaused()) return false;
        Properties file = new Properties();
        if (configuredFfmpeg != null) file.setProperty("ffmpeg", configuredFfmpeg.toString());
        file.setProperty("volume", Float.toString(volume));
        file.setProperty("count", Integer.toString(tracks.size()));
        for (int i = 0; i < tracks.size(); i++) {
            Track track = tracks.get(i);
            String prefix = "track." + i + '.';
            file.setProperty(prefix + "source", track.source().toString());
            file.setProperty(prefix + "audio", track.audio().toString());
            file.setProperty(prefix + "duration", Double.toString(track.duration()));
        }
        Path temp = null;
        try {
            Files.createDirectories(folder());
            temp = Files.createTempFile(folder(), "playlist-", ".tmp");
            try (OutputStream output = Files.newOutputStream(temp)) {
                file.store(output, "Dash Playlist");
            }
            DashConfigSession.checkWrite();
            move(temp, settings());
            return true;
        } catch (IOException exception) {
            status = text("Не вдалося зберегти плейлист.", "Не удалось сохранить плейлист.", "Could not save the playlist.");
            LOGGER.warn("Could not save Dash playlist", exception);
            return false;
        } finally {
            if (temp != null) deleteFile(temp);
        }
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteConverted(Track track) {
        Path audio = track.audio();
        if (audio.equals(track.source())) return;
        Path root = DashConfigSession.fileForSave("dash-playlist");
        if (root != null && root.resolve("converted").toAbsolutePath().normalize().equals(audio.getParent())
                && audio.getFileName().toString().matches("[0-9a-f-]{36}\\.mp3")) deleteFile(audio);
    }

    private static void deleteFile(Path file) {
        if (!DashConfigSession.canSave()) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException exception) {
            LOGGER.debug("Could not remove playlist cache file", exception);
        }
    }

    private static Path pathOrNull(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Path.of(value).toAbsolutePath().normalize();
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static boolean isFfmpeg(Path file) {
        if (file == null || file.getFileName() == null || !Files.isRegularFile(file) || !Files.isExecutable(file)) return false;
        String name = file.getFileName().toString();
        return name.equalsIgnoreCase("ffmpeg") || name.equalsIgnoreCase("ffmpeg.exe");
    }

    private static Path findFfmpeg() {
        String search = System.getenv("PATH");
        if (search == null) return null;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        for (String entry : search.split(Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) continue;
            Path directory = pathOrNull(entry.replace("\"", ""));
            if (directory == null) continue;
            Path command = directory.resolve(windows ? "ffmpeg.exe" : "ffmpeg");
            if (isFfmpeg(command)) return command;
        }
        return null;
    }

    private static String ffmpegMissing() {
        return text("Вибери встановлений FFmpeg.", "Выбери установленный FFmpeg.", "Choose an installed FFmpeg.");
    }

    private static boolean isMp3(Path file) { return hasExtension(file, ".mp3"); }
    private static boolean isMp4(Path file) { return hasExtension(file, ".mp4"); }

    private static boolean hasExtension(Path file, String extension) {
        return file.getFileName() != null && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(extension);
    }

    private static String title(Path file) {
        if (file.getFileName() == null) return "—";
        String name = file.getFileName().toString().replaceAll("\\p{Cntrl}", "").strip();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static double number(String value, double fallback) {
        if (value == null) return fallback;
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static double clampUnit(double number) {
        return Double.isFinite(number) ? Math.clamp(number, 0, 1) : 0;
    }

    private static final class ImportBatch implements Runnable {
        final Minecraft client;
        final Path binary;
        final List<Path> inputs;
        volatile boolean cancelled;
        volatile Process process;

        ImportBatch(Minecraft client, Path binary, List<Path> inputs) {
            this.client = client;
            this.binary = binary;
            this.inputs = inputs;
        }

        void cancel() {
            cancelled = true;
            Process running = process;
            if (running != null) running.destroyForcibly();
        }

        @Override
        public void run() {
            List<Track> imported = new ArrayList<>();
            String failure = "";
            for (Path source : inputs) {
                if (cancelled) break;
                try {
                    if (!Files.isRegularFile(source)) throw new IOException("Input audio file does not exist");
                    if (isMp4(source) && binary == null) {
                        failure = ffmpegMissing();
                        continue;
                    }
                    imported.add(importTrack(source));
                } catch (IOException exception) {
                    if (!cancelled) {
                        failure = title(source);
                        LOGGER.debug("Could not import a Dash playlist track", exception);
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    cancel();
                }
            }
            if (cancelled) {
                imported.forEach(Playlist::deleteConverted);
                return;
            }
            int failed = inputs.size() - imported.size();
            String lastFailure = failure;
            client.execute(() -> finish(imported, failed, lastFailure));
        }

        private Track importTrack(Path source) throws IOException, InterruptedException {
            Path audio = source;
            boolean complete = false;
            try {
                if (isMp4(source)) {
                    Path directory = conversions();
                    if (cancelled || SaveMode.isPaused()) throw new InterruptedException("Playlist paused");
                    Files.createDirectories(directory);
                    audio = directory.resolve(UUID.randomUUID() + ".mp3");
                    ProcessBuilder converter = new ProcessBuilder(binary.toString(), "-hide_banner", "-nostdin",
                            "-v", "error", "-protocol_whitelist", "file,pipe", "-f", "mov", "-i", source.toString(),
                            "-map", "0:a:0", "-vn", "-map_metadata", "-1", "-c:a", "libmp3lame", "-q:a", "2",
                            "-n", audio.toString());
                    Result conversion = run(converter);
                    if (conversion.code() != 0) {
                        if (!cancelled && hasNativeAudio() && conversion.output().contains("Unknown encoder")) {
                            convertWithWindowsEncoder(source, audio);
                        } else {
                            throw new IOException("FFmpeg could not extract the MP4 audio");
                        }
                    }
                }
                double duration = probeDuration(audio);
                complete = true;
                return new Track(source, audio, title(source), duration);
            } finally {
                if (!complete && !audio.equals(source)) deleteFile(audio);
            }
        }

        private void convertWithWindowsEncoder(Path source, Path audio) throws IOException, InterruptedException {
            Path pcmFile = Files.createTempFile(conversions(), "aac-", ".pcm");
            try {
                PlaylistMp4Audio.Pcm pcm = PlaylistMp4Audio.decodeAac(source, pcmFile, () -> cancelled);
                deleteFile(audio);
                if (run(PlaylistMp4Audio.windowsEncoder(binary, pcmFile, pcm, audio)).code() != 0) {
                    throw new IOException("FFmpeg Windows MP3 encoder is unavailable");
                }
            } finally {
                deleteFile(pcmFile);
            }
        }

        private double probeDuration(Path audio) throws IOException, InterruptedException {
            if (hasNativeAudio()) {
                try (PlaylistWindowsAudio nativeAudio = PlaylistWindowsAudio.open(audio)) {
                    double duration = nativeAudio.duration();
                    if (duration > 0) return duration;
                } catch (IOException exception) {
                    if (binary == null) throw exception;
                }
            }
            if (binary == null) throw new IOException("Audio duration was not detected");
            ProcessBuilder probe = new ProcessBuilder(binary.toString(), "-hide_banner", "-nostdin",
                    "-protocol_whitelist", "file,pipe", "-f", "mp3", "-i", audio.toString());
            String output = run(probe).output();
            var time = DURATION.matcher(output);
            if (!time.find() || !AUDIO.matcher(output).find()) throw new IOException("Audio duration was not detected");
            double duration = 3600 * number(time.group(1), 0) + 60 * number(time.group(2), 0) + number(time.group(3), 0);
            if (!Double.isFinite(duration) || duration <= 0) throw new IOException("Invalid track duration");
            return duration;
        }

        private Result run(ProcessBuilder command) throws IOException, InterruptedException {
            Process running = command.redirectErrorStream(true).start();
            process = running;
            if (cancelled) running.destroyForcibly();
            try (InputStream input = running.getInputStream()) {
                byte[] output = input.readNBytes(64 * 1024);
                input.transferTo(OutputStream.nullOutputStream());
                return new Result(running.waitFor(), new String(output, StandardCharsets.UTF_8));
            } finally {
                if (running.isAlive()) running.destroyForcibly();
                process = null;
            }
        }

        private void finish(List<Track> imported, int failed, String latest) {
            if (importing != this || SaveMode.isPaused()) {
                imported.forEach(Playlist::deleteConverted);
                return;
            }
            importing = null;
            if (!imported.isEmpty()) {
                int originalSize = tracks.size();
                tracks.addAll(imported);
                if (!saveOrReport()) {
                    tracks.subList(originalSize, tracks.size()).clear();
                    imported.forEach(Playlist::deleteConverted);
                    return;
                }
            }
            if (failed > 0) {
                status = text("Не вдалося імпортувати: ", "Не удалось импортировать: ", "Could not import: ") + latest;
            } else {
                status = text("Імпортовано треків: ", "Импортировано треков: ", "Tracks imported: ") + imported.size();
            }
        }

        private record Result(int code, String output) {}
    }

    private static final class AudioPlayback implements Runnable {
        final Minecraft client;
        final Path binary;
        final Track track;
        final double start;
        volatile double position;
        volatile boolean cancelled;
        volatile Process decoder;

        AudioPlayback(Minecraft client, Path binary, Track track, double start) {
            this.client = client;
            this.binary = binary;
            this.track = track;
            this.start = start;
            position = start;
        }

        void cancel() {
            cancelled = true;
            Process running = decoder;
            if (running != null) running.destroyForcibly();
        }

        @Override
        public void run() {
            boolean finished = false;
            try {
                if (cancelled) return;
                if (hasNativeAudio()) {
                    try {
                        finished = nativePlayback();
                    } catch (IOException exception) {
                        if (binary == null) throw exception;
                        if (!cancelled) finished = ffmpegPlayback(position);
                    }
                } else if (binary != null) {
                    finished = ffmpegPlayback(start);
                }
            } catch (IOException | IllegalArgumentException | LineUnavailableException exception) {
                if (!cancelled) LOGGER.debug("Could not play a Dash playlist track", exception);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                cancelled = true;
            } finally {
                Process running = decoder;
                if (running != null && running.isAlive()) running.destroyForcibly();
                decoder = null;
                if (!cancelled) {
                    boolean completed = finished;
                    client.execute(() -> finish(completed));
                }
            }
        }

        private boolean nativePlayback() throws IOException, InterruptedException {
            try (PlaylistWindowsAudio audio = PlaylistWindowsAudio.open(track.audio())) {
                if (cancelled) return false;
                int lastVolume = Math.round(volume * 1000);
                audio.setVolume(lastVolume);
                audio.play(start);
                while (!cancelled && audio.isPlaying()) {
                    int changedVolume = Math.round(volume * 1000);
                    if (changedVolume != lastVolume) {
                        audio.setVolume(changedVolume);
                        lastVolume = changedVolume;
                    }
                    position = Math.min(track.duration(), audio.position());
                    Thread.sleep(48);
                }
                return !cancelled;
            }
        }

        private boolean ffmpegPlayback(double from) throws IOException, LineUnavailableException, InterruptedException {
            try (SourceDataLine line = AudioSystem.getSourceDataLine(PCM)) {
                line.open(PCM, CHUNK_BYTES * 3);
                if (cancelled) return false;
                decoder = new ProcessBuilder(binary.toString(), "-hide_banner", "-nostdin", "-v", "error",
                        "-protocol_whitelist", "file,pipe", "-ss", String.format(Locale.ROOT, "%.3f", from),
                        "-f", "mp3", "-i", track.audio().toString(), "-map", "0:a:0", "-vn", "-ac", "2",
                        "-ar", Integer.toString(RATE), "-c:a", "pcm_s16le", "-f", "s16le", "pipe:1")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (cancelled) return false;
                line.start();
                try (InputStream stream = decoder.getInputStream()) {
                    byte[] samples = new byte[CHUNK_BYTES];
                    while (!cancelled) {
                        int bytes = stream.readNBytes(samples, 0, samples.length);
                        bytes -= bytes % PCM_FRAME_BYTES;
                        if (bytes == 0 || cancelled) break;
                        scaleSamples(samples, bytes, volume);
                        line.write(samples, 0, bytes);
                        position = Math.min(track.duration(), from + line.getLongFramePosition() / (double) RATE);
                    }
                }
                if (!cancelled && decoder.waitFor() == 0) {
                    line.drain();
                    return true;
                }
                line.flush();
                return false;
            }
        }

        private void finish(boolean completed) {
            if (playback != this || SaveMode.isPaused()) return;
            playback = null;
            position = completed ? 0 : this.position;
            int index = tracks.indexOf(track);
            if (!completed) {
                status = text("Не вдалося відтворити аудіо.", "Не удалось воспроизвести аудио.", "Could not play the audio.");
            } else if (index >= 0 && index + 1 < tracks.size()) {
                start(client, tracks.get(index + 1), 0);
            }
        }
    }

    private static void scaleSamples(byte[] samples, int length, float gain) {
        if (gain >= .999F) return;
        for (int i = 0; i < length; i += 2) {
            int sample = (samples[i] & 0xff) | (samples[i + 1] << 8);
            int adjusted = Math.round(sample * gain);
            samples[i] = (byte) adjusted;
            samples[i + 1] = (byte) (adjusted >> 8);
        }
    }
}
