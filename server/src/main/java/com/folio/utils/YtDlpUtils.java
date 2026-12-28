package com.folio.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.folio.common.ErrorCode;
import com.folio.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Component
public class YtDlpUtils {
    private static final Logger log = LoggerFactory.getLogger(YtDlpUtils.class);
    private static final String FORMATS = "bv*[vcodec^=avc1][height<=1080][fps<=30]+ba[acodec^=mp4a]"
            + "/bv*[vcodec^=avc1][height<=1080]+ba[acodec^=mp4a]/b[vcodec^=avc1][height<=1080]"
            + "/bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b/bv";
    private final String ytDlpPath;
    private final VideoPlayback playback;
    private final String cookiesFile;
    private final String cookiesFromBrowser;
    private final VideoLinkResolver links;

    public YtDlpUtils(@Value("${tool.ytdlp.path}") String ytDlpPath,
                      VideoPlayback playback,
                      @Value("${tool.ytdlp.cookies:}") String cookiesFile,
                      @Value("${tool.ytdlp.cookies-from-browser:}") String cookiesFromBrowser,
                      VideoLinkResolver links) {
        // 子进程在独立目录运行，配置的相对路径要先在应用目录下解析。裸命令仍按 PATH 查找。
        Path executable = Path.of(ytDlpPath);
        this.ytDlpPath = executable.getParent() == null ? ytDlpPath : executable.toAbsolutePath().toString();
        this.playback = playback;
        this.cookiesFile = cookiesFile;
        this.cookiesFromBrowser = cookiesFromBrowser;
        this.links = links;
    }

    public VideoDownload downloadVideo(String input) throws IOException {
        URI uri = links.resolve(input);
        VideoDownload job = new VideoDownload(Duration.ofMinutes(30));
        try {
            job.run(command(uri, job), "yt-dlp", null);
            Path result = job.path("result.json");
            if (!Files.exists(result)) throw VideoDownload.downloadFailure(job.path("diagnostics.log"));
            JsonNode metadata = playback.readJson(result);
            String ext = metadata.path("ext").asText();
            if (!ext.matches("[A-Za-z0-9]{1,10}")) throw VideoDownload.invalidVideo();
            Path source = job.path("source." + ext);
            job.validateFile(source);
            Path video = playback.playableVideo(job, source);
            job.complete(video, metadata.path("title").asText(uri.getHost()));
            log.info("url_video_downloaded host={} bytes={} converted={}", uri.getHost(), Files.size(video), !video.equals(source));
            return job;
        } catch (IOException | RuntimeException e) {
            job.close();
            throw e;
        }
    }

    private List<String> command(URI uri, VideoDownload job) {
        List<String> command = new ArrayList<>(List.of(ytDlpPath, "--ignore-config", "--no-playlist",
                "--playlist-items", "1", "--match-filters", "!is_live", "--no-progress", "--no-simulate",
                "--js-runtimes", "node", "--socket-timeout", "30", "--retries", "3", "--fragment-retries", "5",
                "--abort-on-unavailable-fragments", "--max-filesize", "2048M",
                "-f", FORMATS, "-S", "res:1080,fps:30,vcodec:h264,acodec:aac", "--merge-output-format", "mp4",
                "--print-to-file", "after_move:%(.{title,ext})j", "result.json", "-o", "source.%(ext)s"));
        String ffmpegDir = playback.ffmpegDir();
        if (!ffmpegDir.isBlank()) command.addAll(List.of("--ffmpeg-location", ffmpegDir));
        if (!cookiesFile.isBlank()) {
            // yt-dlp 会回写 cookie，避免并发任务改写管理员提供的文件。
            try {
                Files.copy(Path.of(cookiesFile), job.path("cookies.txt"));
            } catch (IOException e) {
                throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "服务端视频 Cookie 文件不可读");
            }
            command.addAll(List.of("--cookies", "cookies.txt"));
        } else if (!cookiesFromBrowser.isBlank()) {
            command.addAll(List.of("--cookies-from-browser", cookiesFromBrowser));
        }
        command.addAll(List.of("--", uri.toASCIIString()));
        return command;
    }
}
