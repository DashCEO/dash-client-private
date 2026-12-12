package com.dash.client.client;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import org.jcodec.codecs.aac.AACDecoder;
import org.jcodec.common.Codec;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.containers.mp4.demuxer.MP4Demuxer;

/** Fills a local PCM spool for Windows FFmpeg builds without a bundled AAC decoder. */
final class PlaylistMp4Audio {
    private PlaylistMp4Audio() {}

    record Pcm(boolean bigEndian, int rate, int channels) {
        String demuxer() { return bigEndian ? "s16be" : "s16le"; }
    }

    static Pcm decodeAac(Path source, Path destination, BooleanSupplier cancelled) throws IOException {
        try (var channel = NIOUtils.readableChannel(source.toFile());
             OutputStream output = Files.newOutputStream(destination)) {
            var tracks = MP4Demuxer.createMP4Demuxer(channel).getAudioTracks();
            if (tracks.isEmpty() || tracks.getFirst().getMeta().getCodec() != Codec.AAC) {
                throw new IOException("Built-in MP4 fallback requires an AAC audio track");
            }
            var track = tracks.getFirst();
            AACDecoder decoder = new AACDecoder(track.getMeta().getCodecPrivate());
            byte[] chunk = new byte[8192];
            Pcm pcm = null;
            for (var packet = track.nextFrame(); packet != null && !cancelled.getAsBoolean(); packet = track.nextFrame()) {
                var sample = decoder.decodeFrame(packet.getData(), null);
                var format = sample.getFormat();
                Pcm frameFormat = new Pcm(format.isBigEndian(), format.getSampleRate(), format.getChannels());
                if (format.getSampleSizeInBits() != 16 || !format.isSigned()
                        || pcm != null && !pcm.equals(frameFormat)) {
                    throw new IOException("Unsupported or changing AAC sample format");
                }
                pcm = frameFormat;
                ByteBuffer samples = sample.getData();
                while (samples.hasRemaining()) {
                    int bytes = Math.min(chunk.length, samples.remaining());
                    samples.get(chunk, 0, bytes);
                    output.write(chunk, 0, bytes);
                }
            }
            if (pcm == null || cancelled.getAsBoolean()) throw new IOException("No complete AAC audio was decoded");
            return pcm;
        } catch (RuntimeException exception) {
            throw new IOException("Invalid AAC audio", exception);
        }
    }

    static ProcessBuilder windowsEncoder(Path binary, Path source, Pcm pcm, Path output) {
        return new ProcessBuilder(binary.toString(), "-hide_banner", "-nostdin", "-v", "error",
                "-protocol_whitelist", "file,pipe", "-f", pcm.demuxer(), "-ar", Integer.toString(pcm.rate()),
                "-ac", Integer.toString(pcm.channels()), "-i", source.toString(), "-ar", "44100", "-ac", "2",
                "-c:a", "mp3_mf", "-b:a", "192k", "-frame_size", "1152", "-n", output.toString());
    }
}
