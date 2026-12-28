package com.folio.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.common.ErrorCode;
import com.folio.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 真实媒体工具离线验收。只有测试脚本会把末尾的公网地址替换成生成的本地素材。 */
@EnabledIfEnvironmentVariable(named = "FOLIO_MEDIA_SMOKE", matches = "1")
class VideoImportSmokeTest {
    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(strings = {"mp4", "webm"})
    void downloadsRealMediaAndOnlyTranscodesIncompatibleTracks(String ext) throws Exception {
        Path file = dir.resolve("lecture." + ext);
        boolean mp4 = ext.equals("mp4");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=10", "-f", "lavfi",
                "-i", "sine=frequency=440", "-t", "1", "-threads", "2", "-c:v", mp4 ? "libx264" : "libvpx-vp9",
                "-c:a", mp4 ? "aac" : "libopus", file.toString());
        Path output;
        try (var result = downloader(file).downloadVideo("https://8.8.8.8/lecture")) {
            output = result.video();
            assertEquals("lecture.mp4", result.filename());
            assertEquals(mp4 ? "source.mp4" : "playable.mp4", output.getFileName().toString());
            if (mp4) assertEquals(-1, Files.mismatch(file, output));
            var codecs = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name",
                    "-of", "csv=p=0", output.toString());
            assertEquals(List.of("h264", "aac"), codecs.lines().toList());
            run("ffmpeg", "-v", "error", "-xerror", "-i", output.toString(), "-f", "null", "-");
        }
        assertFalse(Files.exists(output.getParent()));
    }

    @ParameterizedTest
    @CsvSource({"avi,mpeg4,libmp3lame", "mkv,libx264,pcm_s16le", "mp4,mpeg4,aac",
            "mov,libx264,aac", "MP4,libx264,aac"})
    void normalizesLocalUploadsWithoutReencodingCompatibleTracks(String ext, String video, String audio)
            throws Exception {
        Path source = dir.resolve("lecture." + ext);
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=10", "-f", "lavfi",
                "-i", "sine=frequency=440", "-t", "1", "-threads", "2", "-c:v", video,
                "-c:a", audio, source.toString());
        VideoPlayback playback = new VideoPlayback("", new ObjectMapper());
        Path workDir;
        try (var result = playback.prepareUpload(source, source.getFileName().toString())) {
            workDir = result.path("");
            Path output = result.video();
            if (ext.equals("MP4")) {
                assertEquals(source, output);
                assertEquals("lecture.MP4", result.filename());
            } else {
                assertNotEquals(source, output);
                assertEquals("lecture.mp4", result.filename());
            }
            String codecs = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name",
                    "-of", "csv=p=0", output.toString());
            assertEquals(List.of("h264", "aac"), codecs.lines().toList());
            if (video.equals("libx264")) assertTrackCopied(source, output, "0:v:0", "h264");
            if (audio.equals("aac")) assertTrackCopied(source, output, "0:a:0", "adts");
            run("ffmpeg", "-v", "error", "-xerror", "-i", output.toString(), "-f", "null", "-");
        }
        assertTrue(Files.exists(source));
        assertFalse(Files.exists(workDir));
    }

    private void assertTrackCopied(Path source, Path output, String track, String format) throws Exception {
        Path before = dir.resolve("before." + format);
        Path after = dir.resolve("after." + format);
        run("ffmpeg", "-v", "error", "-i", source.toString(), "-map", track, "-c", "copy",
                "-f", format, before.toString());
        run("ffmpeg", "-v", "error", "-i", output.toString(), "-map", track, "-c", "copy",
                "-f", format, after.toString());
        assertEquals(-1L, Files.mismatch(before, after), "Compatible track changed: " + track);
    }

    @Test void preservesSilentVideoWhileRemuxingALocalMkv() throws Exception {
        Path source = dir.resolve("slides.mkv");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=10", "-t", "1",
                "-threads", "2", "-c:v", "libx264", source.toString());
        var playback = new VideoPlayback("", new ObjectMapper());
        try (var result = playback.prepareUpload(source, "slides.mkv")) {
            assertEquals("slides.mp4", result.filename());
            String streams = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name",
                    "-of", "csv=p=0", result.video().toString());
            assertEquals(List.of("h264"), streams.lines().toList());
            assertTrackCopied(source, result.video(), "0:v:0", "h264");
        }
    }

    @Test
    void mergesSeparateVideoAndAudioWithTheRealDownloader() throws Exception {
        Path video = dir.resolve("video.mp4"), audio = dir.resolve("audio.m4a");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=10", "-t", "1",
                "-threads", "2", "-c:v", "libx264", video.toString());
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440", "-t", "1", audio.toString());
        Path info = Files.writeString(dir.resolve("formats.json"), """
                {"id":"av12","title":"课程 第一章","extractor":"fixture","formats":[
                  {"url":"%s","format_id":"30280","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2"},
                  {"url":"%s","format_id":"80","ext":"mp4","vcodec":"avc1.640028","height":90,"fps":10,"acodec":"none"}
                ]}
                """.formatted(audio.toUri(), video.toUri()));
        Path script = Files.writeString(dir.resolve("merge"), """
                #!/bin/bash
                set -eu
                [[ "${!#}" == 'https://www.bilibili.com/video/av12?p=2' ]]
                exec yt-dlp --enable-file-urls --load-info-json "%s" "${@:1:$#-2}"
                """.formatted(info));
        assertTrue(script.toFile().setExecutable(true));
        var resolver = new VideoLinkResolver() {
            @Override void checkPublic(String host) { assertEquals("www.bilibili.com", host); }
        };
        var downloader = new YtDlpUtils(script.toString(), new VideoPlayback("", new ObjectMapper()), "", "", resolver);
        try (var result = downloader.downloadVideo("【课程】https://m.bilibili.com/video/av12?p=2&t=42")) {
            assertEquals("课程 第一章.mp4", result.filename());
            assertEquals("source.mp4", result.video().getFileName().toString());
            var codecs = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name",
                    "-of", "csv=p=0", result.video().toString());
            assertEquals(List.of("h264", "aac"), codecs.lines().toList());
        }
    }

    @Test
    void rejectsAudioDisguisedAsMp4() throws Exception {
        Path file = dir.resolve("lecture.mp4");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440", "-t", "1", file.toString());
        var error = assertThrows(BusinessException.class, () -> downloader(file).downloadVideo("https://8.8.8.8/lecture"));
        assertEquals(ErrorCode.UNPROCESSABLE, error.errorCode());
        assertTrue(error.getMessage().contains("有效的视频"));
        var playback = new VideoPlayback("", new ObjectMapper());
        var localError = assertThrows(BusinessException.class,
                () -> playback.prepareUpload(file, "lecture.mp4"));
        assertEquals(ErrorCode.UNPROCESSABLE, localError.errorCode());
    }

    private YtDlpUtils downloader(Path fixture) throws IOException {
        Path script = Files.writeString(dir.resolve("fixture"), """
                #!/bin/bash
                set -eu
                [[ "${!#}" == https://8.8.8.8/lecture ]]
                exec yt-dlp --enable-file-urls "${@:1:$#-1}" "%s"
                """.formatted(fixture.toUri()));
        assertTrue(script.toFile().setExecutable(true));
        return new YtDlpUtils(script.toString(), new VideoPlayback("", new ObjectMapper()), "", "", new VideoLinkResolver());
    }

    private static String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
