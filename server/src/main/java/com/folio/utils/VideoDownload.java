package com.folio.utils;

import com.folio.common.ErrorCode;
import com.folio.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** 一次导入独占一个目录，包含下载分片、Cookie 副本、诊断和转码产物。 */
public final class VideoDownload implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(VideoDownload.class);
    private static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    private final Path directory;
    private final long deadline;
    private Path video;
    private String filename;

    VideoDownload(Duration timeout) throws IOException {
        directory = Files.createTempDirectory("folio-import-");
        deadline = System.nanoTime() + timeout.toNanos();
    }

    Path path(String name) {
        return directory.resolve(name);
    }

    void complete(Path video, String title) {
        this.video = video;
        String name = title.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]+", " ").strip();
        if (name.toLowerCase(Locale.ROOT).endsWith(".mp4")) name = name.substring(0, name.length() - 4);
        if (name.isBlank()) name = "在线视频";
        int length = Math.min(name.codePointCount(0, name.length()), 120);
        filename = name.substring(0, name.offsetByCodePoints(0, length)) + ".mp4";
    }

    void completeUpload(Path video, String filename) {
        this.video = video;
        this.filename = filename.toLowerCase(Locale.ROOT).endsWith(".mp4") ? filename
                : filename.substring(0, filename.lastIndexOf('.')) + ".mp4";
    }

    public Path video() { return video; }
    public String filename() { return filename; }

    void validateFile(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) == 0) throw invalidVideo();
        if (Files.size(file) > MAX_BYTES) throw tooLarge();
    }

    void run(List<String> command, String tool, Path output) throws IOException {
        Path diagnostics = path("diagnostics.log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                .redirectError(diagnostics.toFile());
        if (output == null) builder.redirectErrorStream(true).redirectOutput(diagnostics.toFile());
        else builder.redirectOutput(output.toFile());
        if (System.nanoTime() >= deadline) throw timeout();
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "服务端无法启动 " + tool + "，请检查安装和路径");
        }
        try {
            while (!process.waitFor(1, TimeUnit.SECONDS)) {
                if (System.nanoTime() >= deadline) throw timeout();
                // 分片流可能不声明总长度，不能只依赖 yt-dlp 的 --max-filesize。
                try (var files = Files.list(directory)) {
                    if (files.anyMatch(file -> file.toFile().length() > MAX_BYTES)) throw tooLarge();
                }
            }
            if (process.exitValue() != 0) {
                log.warn("video_tool_failed tool={} exit={}", tool, process.exitValue());
                if (!tool.equals("yt-dlp")) throw invalidVideo();
                throw downloadFailure(diagnostics);
            }
        } catch (InterruptedException e) {
            stop(process);
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "视频导入已中断");
        } finally {
            if (process.isAlive()) stop(process);
        }
    }

    private static void stop(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static BusinessException timeout() {
        return new BusinessException(ErrorCode.GATEWAY_TIMEOUT, "视频处理超时，请稍后重试或分段上传");
    }

    // 只检查有界的诊断尾部，不将源站签名、Cookie 路径或子进程输出返回给用户。
    static BusinessException downloadFailure(Path diagnostics) throws IOException {
        String message;
        try (var file = new RandomAccessFile(diagnostics.toFile(), "r")) {
            byte[] bytes = new byte[(int) Math.min(file.length(), 8192)];
            file.seek(file.length() - bytes.length);
            file.readFully(bytes);
            message = new String(bytes, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        }
        if (message.contains("max-filesize") || message.contains("larger than max")) return tooLarge();
        if (message.contains("unsupported url")) return new BusinessException(ErrorCode.UNPROCESSABLE, "暂不支持这个视频链接");
        if (message.contains("http error 429")) return new BusinessException(ErrorCode.RATE_LIMITED, "源站限制了请求频率，请稍后重试");
        if (message.contains("http error 412") || message.contains("http error 403") || message.contains("sign in")
                || message.contains("login") || message.contains("cookies")) {
            return new BusinessException(ErrorCode.UNPROCESSABLE, "源站限制访问，请检查视频权限和服务端 Cookie，或上传本地文件");
        }
        if (message.contains("ffmpeg") || message.contains("no such option")) {
            return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "请检查服务端 yt-dlp 版本和 FFmpeg 安装");
        }
        return new BusinessException(ErrorCode.UNPROCESSABLE, "无法下载视频，请检查链接和源站可用性，或上传本地文件");
    }

    static BusinessException invalidVideo() {
        return new BusinessException(ErrorCode.UNPROCESSABLE, "未获得有效的视频文件，请检查视频是否完整且含有可播放的画面");
    }

    private static BusinessException tooLarge() {
        return new BusinessException(ErrorCode.PAYLOAD_TOO_LARGE, "视频超过 2 GiB，请压缩或分段上传");
    }

    @Override
    public void close() {
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("temporary_video_cleanup_failed path={}", path);
                }
            });
        } catch (IOException e) {
            log.warn("temporary_video_directory_cleanup_failed path={}", directory);
        }
    }
}
