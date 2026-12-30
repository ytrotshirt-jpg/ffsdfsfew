package com.example.muzica;

import net.minecraft.core.BlockPos;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.InputStream;
import java.util.List;
import java.util.function.Consumer;

/** yt-dlp -> ffmpeg -> placa de sunet, fara sa salveze nimic pe disc. */
public class AudioPlayer {
    public final BlockPos pos;
    public final String dimension;
    public volatile float volume;
    public volatile boolean done;
    private volatile SourceDataLine output;

    /** Cat s-a redat din piesa, in microsecunde. */
    public long positionMicros() {
        SourceDataLine line = output;
        return line == null ? 0 : line.getMicrosecondPosition();
    }

    private final String url;
    private final Consumer<String> onError;
    private volatile boolean stopped;
    private volatile List<Process> processes = List.of();

    public AudioPlayer(String url, BlockPos pos, String dimension, Consumer<String> onError) {
        this.url = url;
        this.pos = pos;
        this.dimension = dimension;
        this.onError = onError;
    }

    public void start() {
        Thread thread = new Thread(this::play, "muzica-audio");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        stopped = true;
        processes.forEach(Process::destroy);
    }

    private void play() {
        try {
            processes = ProcessBuilder.startPipeline(List.of(
                    new ProcessBuilder("yt-dlp", "--ignore-config", "--no-playlist", "--quiet",
                            "-f", "bestaudio/best", "-o", "-", "--", url)
                            .redirectError(ProcessBuilder.Redirect.DISCARD),
                    new ProcessBuilder("ffmpeg", "-loglevel", "error", "-i", "pipe:0",
                            "-f", "s16le", "-ar", "48000", "-ac", "2", "pipe:1")
                            .redirectError(ProcessBuilder.Redirect.DISCARD)));
            if (stopped) return;

            AudioFormat format = new AudioFormat(48000, 16, 2, true, false);
            boolean heard = false;
            try (InputStream in = processes.get(processes.size() - 1).getInputStream();
                 SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format, 48000);
                line.start();
                output = line;
                byte[] buffer = new byte[4096];
                int read;
                while (!stopped && (read = in.readNBytes(buffer, 0, buffer.length)) > 0) {
                    heard = true;
                    applyVolume(buffer, read, volume);
                    line.write(buffer, 0, read - read % 4);
                }
                if (!stopped) line.drain();
                output = null;
                done = true;
            }
            if (!heard && !stopped) onError.accept("Nu am putut reda linkul. Actualizeaza yt-dlp.");
        } catch (Exception e) {
            if (!stopped) onError.accept("Eroare audio (ai yt-dlp si ffmpeg instalate?): " + e.getMessage());
        } finally {
            output = null;
            done = true;
            processes.forEach(Process::destroy);
        }
    }

    private static void applyVolume(byte[] data, int length, float volume) {
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
            sample = (int) (sample * volume);
            data[i] = (byte) sample;
            data[i + 1] = (byte) (sample >> 8);
        }
    }
}
