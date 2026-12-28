package com.folio.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

@Component
public class FfmpegUtils {

    private static final Logger log = LoggerFactory.getLogger(FfmpegUtils.class);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(15);
    private static final String KEY_FRAME_FILTER =
            "select=eq(n\\,0)+gt(scene\\,0.35)+gte(t-prev_selected_t\\,30),showinfo";

    private final String ffmpegExecutable;

    public FfmpegUtils(@Value("${tool.ffmpeg.dir:}") String ffmpegDir) {
        this.ffmpegExecutable = resolveExecutable(ffmpegDir);
    }

    static String resolveExecutable(String ffmpegDir) {
        if (ffmpegDir == null || ffmpegDir.isBlank()) {
            return "ffmpeg";
        }
        Path configured = Path.of(ffmpegDir.trim()).toAbsolutePath();
        if (Files.isRegularFile(configured)) {
            return configured.toString();
        }
        return configured.resolve("ffmpeg").toString();
    }

    public String executable() {
        return ffmpegExecutable;
    }

    public List<String> buildAudioSegmentCommand(String videoPath, Path outputPattern, int segmentSeconds) {
        if (segmentSeconds <= 0) {
            throw new IllegalArgumentException("segmentSeconds must be positive");
        }
        // 直接输出 16kHz 单声道 16-bit PCM WAV 分片：免去 libmp3lame 编码开销，
        // 同时让本地/云端 ASR 免于二次 MP3 解码与重采样，且流式 WAV 头兼容 pipe:0 与主流转写接口。
        return List.of(
                ffmpegExecutable,
                "-nostdin",
                "-hide_banner",
                "-loglevel", "error",
                "-y",
                "-i", videoPath,
                "-vn", "-sn", "-dn",
                "-ac", "1",
                "-ar", "16000",
                "-c:a", "pcm_s16le",
                "-f", "segment",
                "-segment_time", String.valueOf(segmentSeconds),
                "-segment_format", "wav",
                "-reset_timestamps", "1",
                outputPattern.toString()
        );
    }

    public List<String> buildKeyFrameCommand(String videoPath, Path outputPattern) {
        return List.of(
                ffmpegExecutable,
                "-nostdin",
                "-y",
                "-i", videoPath,
                "-an", "-sn", "-dn",
                "-vf", KEY_FRAME_FILTER,
                // 用 -fps_mode 而非 -vsync：后者自 ffmpeg 5.0 起弃用、8.0 起移除，
                // 在 ffmpeg 9 上会直接报 "Unrecognized option 'vsync'" 导致抽帧失败。
                "-fps_mode", "vfr",
                outputPattern.toString()
        );
    }

    public void segmentAudioToWav(String videoPath, Path outputPattern, int segmentSeconds) throws Exception {
        try {
            runCommand(buildAudioSegmentCommand(videoPath, outputPattern, segmentSeconds), null, DEFAULT_TIMEOUT);
        } catch (IllegalStateException error) {
            // A silent slide deck is valid. Confirm absence of audio before suppressing a failure.
            Path binary = Path.of(ffmpegExecutable);
            String probe = binary.resolveSibling(ffmpegExecutable.endsWith(".exe") ? "ffprobe.exe" : "ffprobe").toString();
            var streams = new java.util.ArrayList<String>();
            try {
                runCommand(List.of(probe, "-v", "error", "-show_entries", "stream=codec_type",
                        "-of", "csv=p=0", videoPath), streams::add, Duration.ofSeconds(30));
            } catch (java.io.IOException | IllegalStateException probeError) {
                error.addSuppressed(probeError);
                throw error;
            }
            if (!streams.contains("video") || streams.contains("audio")) throw error;
        }
    }

    public void extractKeyFrames(String videoPath, Path outputPattern, Consumer<String> lineConsumer) throws Exception {
        runCommand(buildKeyFrameCommand(videoPath, outputPattern), lineConsumer, DEFAULT_TIMEOUT);
    }

    public void runCommand(List<String> command, Consumer<String> lineConsumer, Duration timeout) throws Exception {
        Path logPath = lineConsumer == null ? null : Files.createTempFile("folio-ffmpeg-", ".log");
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            if (logPath != null) {
                builder.redirectOutput(logPath.toFile());
            } else {
                builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            }
            process = builder.start();
            long timeoutMillis = Math.max(1L, timeout.toMillis());
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                destroyProcess(process);
                throw new IllegalStateException("FFmpeg 执行超时");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("FFmpeg 执行失败");
            }
            if (logPath != null) {
                try (Stream<String> lines = Files.lines(logPath)) {
                    lines.forEach(lineConsumer);
                }
            }
        } catch (InterruptedException e) {
            destroyProcess(process);
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            destroyProcess(process);
            if (logPath != null) {
                try {
                    Files.deleteIfExists(logPath);
                } catch (Exception e) {
                    log.warn("ffmpeg_log_cleanup_failed path={}", logPath, e);
                }
            }
        }
    }

    private void destroyProcess(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroyForcibly();
        boolean interrupted = Thread.interrupted();
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
