package com.folio.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private static final List<String> INPUT_OPTIONS = List.of("-v", "error", "-protocol_whitelist", "file",
            "-format_whitelist", "mov,matroska,webm,flv,mpegts,avi,mpeg");
    private final String ytDlpPath;
    private final String ffmpegDir;
    private final String cookiesFile;
    private final String cookiesFromBrowser;
    private final VideoLinkResolver links;
    private final ObjectMapper mapper;

    public YtDlpUtils(@Value("${tool.ytdlp.path}") String ytDlpPath,
                      @Value("${tool.ffmpeg.dir}") String ffmpegDir,
                      @Value("${tool.ytdlp.cookies:}") String cookiesFile,
                      @Value("${tool.ytdlp.cookies-from-browser:}") String cookiesFromBrowser,
                      VideoLinkResolver links, ObjectMapper mapper) {
        // 子进程在独立目录运行，配置的相对路径要先在应用目录下解析。裸命令仍按 PATH 查找。
        Path executable = Path.of(ytDlpPath);
        this.ytDlpPath = executable.getParent() == null ? ytDlpPath : executable.toAbsolutePath().toString();
        this.ffmpegDir = ffmpegDir.isBlank() ? "" : Path.of(ffmpegDir).toAbsolutePath().toString();
        this.cookiesFile = cookiesFile;
        this.cookiesFromBrowser = cookiesFromBrowser;
        this.links = links;
        this.mapper = mapper;
    }

    public VideoDownload downloadVideo(String input) throws IOException {
        URI uri = links.resolve(input);
        VideoDownload job = new VideoDownload(Duration.ofMinutes(30));
        try {
            job.run(command(uri, job), "yt-dlp", null);
            Path result = job.path("result.json");
            if (!Files.exists(result)) throw VideoDownload.downloadFailure(job.path("diagnostics.log"));
            JsonNode metadata = readJson(result);
            String ext = metadata.path("ext").asText();
            if (!ext.matches("[A-Za-z0-9]{1,10}")) throw VideoDownload.invalidVideo();
            Path source = job.path("source." + ext);
            job.validateFile(source);
            Path video = playableVideo(job, source);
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

    private Path playableVideo(VideoDownload job, Path source) throws IOException {
        List<String> probe = new ArrayList<>();
        probe.add(tool("ffprobe"));
        probe.addAll(INPUT_OPTIONS);
        probe.addAll(List.of("-show_entries",
                "format=format_name,duration:stream=codec_type,codec_name,pix_fmt,width,height:stream_disposition=attached_pic",
                "-of", "json", source.toString()));
        Path info = job.path("probe.json");
        job.run(probe, "ffprobe", info);
        JsonNode media = readJson(info);
        JsonNode video = null, audio = null;
        for (JsonNode stream : media.path("streams")) {
            String type = stream.path("codec_type").asText();
            if (type.equals("video") && video == null && stream.path("disposition").path("attached_pic").asInt() == 0) {
                video = stream;
            }
            if (type.equals("audio") && audio == null) audio = stream;
        }
        if (video == null || video.path("width").asInt() <= 0 || video.path("height").asInt() <= 0
                || media.path("format").path("duration").asDouble() <= 0) throw VideoDownload.invalidVideo();
        boolean copyVideo = video.path("codec_name").asText().equals("h264") && video.path("pix_fmt").asText().equals("yuv420p");
        boolean copyAudio = audio == null || audio.path("codec_name").asText().equals("aac");
        if (copyVideo && copyAudio && source.equals(job.path("source.mp4"))
                && media.path("format").path("format_name").asText().contains("mp4")) return source;

        // 换容器无法改变编码。只转换浏览器不兼容的轨道，避免重复编码和画质损耗。
        Path output = job.path("playable.mp4");
        List<String> convert = new ArrayList<>(List.of(tool("ffmpeg"), "-nostdin"));
        convert.addAll(INPUT_OPTIONS);
        convert.addAll(List.of("-i", source.toString(), "-map", "0:V:0", "-map", "0:a:0?"));
        if (copyVideo) convert.addAll(List.of("-c:v", "copy"));
        else convert.addAll(List.of("-c:v", "libx264", "-pix_fmt", "yuv420p", "-threads", "2",
                "-preset", "veryfast", "-vf", "scale=-2:trunc(min(1080\\,ih)/2)*2"));
        convert.addAll(List.of("-c:a", copyAudio ? "copy" : "aac", "-movflags", "+faststart", output.toString()));
        job.run(convert, "ffmpeg", null);
        job.validateFile(output);
        return output;
    }

    private String tool(String name) {
        return ffmpegDir.isBlank() ? name : Path.of(ffmpegDir, name).toString();
    }

    private JsonNode readJson(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 256 * 1024) throw VideoDownload.invalidVideo();
        try {
            return mapper.readTree(path.toFile());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw VideoDownload.invalidVideo();
        }
    }
}
