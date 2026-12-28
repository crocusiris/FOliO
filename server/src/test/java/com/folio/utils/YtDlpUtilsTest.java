package com.folio.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.common.ErrorCode;
import com.folio.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class YtDlpUtilsTest {
    @TempDir Path dir;

    @ParameterizedTest
    @CsvSource({"Unsupported URL,UNPROCESSABLE,暂不支持", "HTTP Error 412,UNPROCESSABLE,Cookie",
            "HTTP Error 429,RATE_LIMITED,稍后重试", "larger than max-filesize,PAYLOAD_TOO_LARGE,2 GiB",
            "no such option,SERVICE_UNAVAILABLE,版本"})
    void classifiesErrorsAndDeletesPartialDownloads(String diagnostic, ErrorCode code, String detail) throws Exception {
        Path script = tool("yt-dlp", """
                pwd > "$(dirname "$0")/location"
                touch source.webm.part source.f123.mp4
                echo 'ERROR: %s https://cdn.example/?token=secret' >&2
                exit 1
                """.formatted(diagnostic));
        var error = assertThrows(BusinessException.class, () -> downloader(script, "").downloadVideo("https://8.8.8.8/v"));
        assertEquals(code, error.errorCode());
        assertTrue(error.getMessage().contains(detail));
        assertFalse(error.getMessage().contains("secret"));
        assertFalse(Files.exists(Path.of(Files.readString(dir.resolve("location")).strip())));
    }

    @Test void passesOneCanonicalArgumentCopiesCookiesAndKeepsTitleOutOfPaths() throws Exception {
        Path cookie = Files.writeString(dir.resolve("private.txt"), "original");
        Path script = tool("yt-dlp", """
                printf '%s\\n' "$@" > args
                test "$(cat cookies.txt)" = original
                echo new > cookies.txt
                echo '{"title":"课程/第一章:绪论.mp4","ext":"mp4"}' > result.json
                echo content > source.mp4
                """);
        tool("ffprobe", """
                echo '{"format":{"format_name":"mov,mp4","duration":"3"},"streams":[
                  {"codec_type":"video","codec_name":"h264","width":100,"height":100,"pix_fmt":"yuv420p"}]}'
                """);
        Path file;
        try (var result = downloader(script, cookie.toString()).downloadVideo("m.bilibili.com/video/av12?p=3&t=45")) {
            file = result.video();
            assertEquals("课程 第一章 绪论.mp4", result.filename());
            assertEquals("source.mp4", file.getFileName().toString());
            var args = Files.readAllLines(result.path("args"));
            assertEquals(List.of("--", "https://www.bilibili.com/video/av12?p=3"), args.subList(args.size() - 2, args.size()));
            assertTrue(args.containsAll(List.of("--ignore-config", "--no-playlist", "--no-progress", "--cookies")));
            assertFalse(args.contains("--cookies-from-browser"));
            assertFalse(args.contains("--enable-file-urls"));
        }
        assertFalse(Files.exists(file.getParent()));
        assertEquals("original", Files.readString(cookie));
    }

    @Test void missingToolIsAnActionableServiceError() {
        var error = assertThrows(BusinessException.class,
                () -> downloader(dir.resolve("missing"), "").downloadVideo("https://cdn.example/v"));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, error.errorCode());
        assertTrue(error.getMessage().contains("yt-dlp"));
    }

    @Test void abortsSlowProcessAndCleansWorkingDirectory() throws Exception {
        Path directory;
        try (var job = new VideoDownload(Duration.ofMillis(50))) {
            directory = job.path("");
            var error = assertThrows(BusinessException.class, () ->
                    job.run(List.of("/bin/sh", "-c", "touch leftover.part; exec sleep 15"), "yt-dlp", null));
            assertEquals(ErrorCode.GATEWAY_TIMEOUT, error.errorCode());
        }
        assertFalse(Files.exists(directory));
    }

    @Test void interruptionCancelsProcessAndPreservesInterruptStatus() throws Exception {
        try (var job = new VideoDownload(Duration.ofSeconds(20))) {
            Thread.currentThread().interrupt();
            var error = assertThrows(BusinessException.class, () ->
                    job.run(List.of("sleep", "10"), "yt-dlp", null));
            assertTrue(Thread.interrupted());
            assertEquals(ErrorCode.SERVICE_UNAVAILABLE, error.errorCode());
        } finally {
            Thread.interrupted();
        }
    }

    @Test void rejectsMissingEmptyAndOversizedFiles() throws IOException {
        try (var job = new VideoDownload(Duration.ofSeconds(5))) {
            Path output = job.path("source.mp4");
            assertThrows(BusinessException.class, () -> job.validateFile(output));
            Files.createFile(output);
            assertThrows(BusinessException.class, () -> job.validateFile(output));
            try (var file = new java.io.RandomAccessFile(output.toFile(), "rw")) {
                file.setLength(2147483649L);
            }
            var error = assertThrows(BusinessException.class, () -> job.validateFile(output));
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, error.errorCode());
        }
    }

    private YtDlpUtils downloader(Path script, String cookie) {
        var resolver = new VideoLinkResolver() {
            @Override void checkPublic(String host) { }
        };
        return new YtDlpUtils(script.toString(), new VideoPlayback(dir.toString(), new ObjectMapper()), cookie, "chrome", resolver);
    }

    private Path tool(String name, String contents) throws IOException {
        Path script = Files.writeString(dir.resolve(name), "#!/bin/sh\nset -eu\n" + contents);
        assertTrue(script.toFile().setExecutable(true));
        return script;
    }
}
