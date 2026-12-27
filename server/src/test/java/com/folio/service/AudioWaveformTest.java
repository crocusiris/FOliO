package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.VideoContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AudioWaveformTest {
    @TempDir Path audio;

    @Test
    void ordersChunksNumericallyAndScalesAcrossTheirCombinedDuration() throws Exception {
        write("audio_1000.wav", 1024, Short.MIN_VALUE);
        write("audio_999.wav", 3072, (short) 16384);
        List<Integer> levels = AudioWaveform.read(audio);
        assertThat(levels).hasSize(2048);
        assertThat(levels.subList(0, 1536)).containsOnly(50);
        assertThat(levels.subList(1536, levels.size())).containsOnly(100);
    }

    @Test
    void missingInvalidOrSilentAudioDoesNotBlockAnalysis() throws Exception {
        assertThat(AudioWaveform.read(audio)).isEmpty();
        write("audio_000.wav", 4, (short) 0);
        assertThat(AudioWaveform.read(audio)).containsExactly(0, 0, 0, 0);
        Files.writeString(audio.resolve("audio_001.wav"), "partial");
        assertThat(AudioWaveform.read(audio)).isEmpty();
    }

    @Test
    void readsOldCheckpointsAndRetainsNewWaveforms() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        assertThat(mapper.readValue("{\"source\":\"video\",\"segments\":[]}", VideoContext.class).waveform()).isEmpty();
        var context = new VideoContext("video", "", List.of(), List.of(1, 100));
        assertThat(mapper.readValue(mapper.writeValueAsBytes(context), VideoContext.class)).isEqualTo(context);
    }

    private void write(String name, int frames, short value) throws Exception {
        var samples = ByteBuffer.allocate(2 * frames).order(ByteOrder.LITTLE_ENDIAN);
        while (samples.hasRemaining()) samples.putShort(value);
        var format = new AudioFormat(16_000, 16, 1, true, false);
        try (var stream = new AudioInputStream(new ByteArrayInputStream(samples.array()), format, frames)) {
            AudioSystem.write(stream, AudioFileFormat.Type.WAVE, audio.resolve(name).toFile());
        }
    }
}
