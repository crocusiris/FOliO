package com.folio.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Summarize the existing 16 kHz mono PCM chunks before the ASR work directory is removed. */
final class AudioWaveform {
    private static final Logger log = LoggerFactory.getLogger(AudioWaveform.class);
    private static final int MAX_BINS = 2048;

    private AudioWaveform() {}

    static List<Integer> read(Path directory) {
        if (!Files.isDirectory(directory)) return List.of();
        try (var files = Files.list(directory)) {
            List<Path> chunks = files.filter(path -> path.getFileName().toString().matches("audio_[0-9]+\\.wav"))
                    .sorted(Comparator.comparingInt(path -> {
                        String name = path.getFileName().toString();
                        return Integer.parseInt(name.substring(6, name.length() - 4));
                    })).toList();
            long frames = 0;
            for (Path chunk : chunks) {
                var header = AudioSystem.getAudioFileFormat(chunk.toFile());
                AudioFormat format = header.getFormat();
                if (header.getFrameLength() < 0 || format.getFrameSize() != 2 || format.getChannels() != 1
                        || format.isBigEndian() || !AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                        || format.getSampleRate() != 16_000 || format.getSampleSizeInBits() != 16) return List.of();
                frames += header.getFrameLength();
            }
            if (frames == 0) return List.of();

            // Each bin covers the same time span, including across chunk boundaries.
            int count = (int) Math.min(frames, MAX_BINS);
            double[] energy = new double[count];
            byte[] buffer = new byte[16_384];
            long cursor = 0;
            for (Path chunk : chunks) {
                try (var stream = AudioSystem.getAudioInputStream(chunk.toFile())) {
                    int length;
                    while ((length = stream.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted()) return List.of();
                        for (int i = 0; i < length; i += 2) {
                            int sample = (buffer[i] & 0xff) | (buffer[i + 1] << 8);
                            energy[(int) (cursor++ * count / frames)] += sample * sample;
                        }
                    }
                }
            }
            if (cursor != frames) return List.of();
            double peak = Math.max(1, Arrays.stream(energy).max().orElse(0));
            return Arrays.stream(energy).mapToObj(bin -> (int) Math.round(100 * Math.sqrt(bin / peak))).toList();
        } catch (IOException | UnsupportedAudioFileException | RuntimeException e) {
            // A missing visualization must never fail a successful analysis.
            log.warn("waveform_unavailable reason={}", e.toString());
            return List.of();
        }
    }
}
