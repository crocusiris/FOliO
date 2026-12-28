package com.folio.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FfmpegUtilsTest {

    @Test
    void audioSegmentCommandExtracts16kMonoPcmWavWithoutMp3Encoding() {
        FfmpegUtils ffmpeg = new FfmpegUtils("");

        List<String> command = ffmpeg.buildAudioSegmentCommand(
                "/tmp/source.mp4", Path.of("/tmp/audio/audio_%03d.wav"), 60);

        assertThat(command).containsSequence("-i", "/tmp/source.mp4");
        assertThat(command).contains("-vn", "-sn", "-dn");
        assertThat(command).containsSequence("-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le");
        assertThat(command).containsSequence(
                "-f", "segment", "-segment_time", "60", "-segment_format", "wav", "-reset_timestamps", "1");
        assertThat(command).doesNotContain("libmp3lame");
        assertThat(command.get(command.size() - 1)).endsWith("audio_%03d.wav");
    }

    @Test
    void keyFrameCommandPreservesSelectionFilterAndDisablesNonVideoStreams() {
        FfmpegUtils ffmpeg = new FfmpegUtils("");

        List<String> command = ffmpeg.buildKeyFrameCommand(
                "/tmp/source.mp4", Path.of("/tmp/frames/frame_%06d.jpg"));

        assertThat(command).contains("-nostdin", "-an", "-sn", "-dn");
        assertThat(command).containsSequence(
                "-vf", "select=eq(n\\,0)+gt(scene\\,0.35)+gte(t-prev_selected_t\\,30),showinfo");
        assertThat(command).containsSequence("-fps_mode", "vfr");
    }

    @Test
    void resolvesExecutableFromBlankDirectoryOrDirectPath(@TempDir Path dir) throws Exception {
        assertThat(new FfmpegUtils("").executable()).isEqualTo("ffmpeg");
        assertThat(new FfmpegUtils(dir.toString()).executable())
                .isEqualTo(dir.toAbsolutePath().resolve("ffmpeg").toString());

        Path binary = Files.writeString(dir.resolve("custom-ffmpeg"), "#!/bin/sh\n");
        assertThat(new FfmpegUtils(binary.toString()).executable())
                .isEqualTo(binary.toAbsolutePath().toString());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void extractKeyFramesFeedsShowinfoLinesToConsumer(@TempDir Path dir) throws Exception {
        Path fake = fakeFfmpeg(dir, """
                echo '[Parsed_showinfo_1] n:0 pts:0 pts_time:12.500' >&2
                exit 0
                """);
        FfmpegUtils ffmpeg = new FfmpegUtils(fake.toString());
        List<String> lines = new ArrayList<>();

        ffmpeg.extractKeyFrames("/tmp/in.mp4", dir.resolve("frame_%06d.jpg"), lines::add);

        assertThat(lines).anyMatch(line -> line.contains("pts_time:12.500"));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void suppressesAudioExtractionFailureOnlyForConfirmedVideoWithoutAudio(@TempDir Path dir) throws Exception {
        Path fake = fakeFfmpeg(dir, "exit 1\n");
        Path probe = dir.resolve("ffprobe");
        Files.writeString(probe, """
                #!/bin/sh
                for source in "$@"; do :; done
                case "$source" in
                    silent.mp4) echo video ;;
                    audible.mp4) echo video; echo audio ;;
                    *) echo subtitle ;;
                esac
                """);
        Files.setPosixFilePermissions(probe, PosixFilePermissions.fromString("rwx------"));
        FfmpegUtils ffmpeg = new FfmpegUtils(fake.toString());
        Path pattern = dir.resolve("audio_%03d.wav");

        ffmpeg.segmentAudioToWav("silent.mp4", pattern, 60);
        for (String source : List.of("audible.mp4", "subtitles.srt")) {
            assertThatThrownBy(() -> ffmpeg.segmentAudioToWav(source, pattern, 60))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("FFmpeg 执行失败");
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void nonZeroExitThrowsIllegalStateException(@TempDir Path dir) throws Exception {
        Path fake = fakeFfmpeg(dir, "exit 1\n");
        FfmpegUtils ffmpeg = new FfmpegUtils(fake.toString());

        assertThatThrownBy(() -> ffmpeg.segmentAudioToWav("/tmp/in.mp4", dir.resolve("audio_%03d.wav"), 60))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("FFmpeg 执行失败");
    }

    private Path fakeFfmpeg(Path dir, String body) throws Exception {
        Path script = dir.resolve("ffmpeg");
        Files.writeString(script, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        return script;
    }
}
