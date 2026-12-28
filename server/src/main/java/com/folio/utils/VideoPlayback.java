package com.folio.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** 对本地上传和链接下载使用同一套浏览器兼容性检查与按轨转码规则。 */
@Component
public class VideoPlayback {
    private static final List<String> INPUT_OPTIONS = List.of("-v", "error", "-protocol_whitelist", "file",
            "-format_whitelist", "mov,matroska,webm,flv,mpegts,avi,mpeg");
    private final String ffmpegDir;
    private final String ffmpeg;
    private final String ffprobe;
    private final ObjectMapper mapper;

    public VideoPlayback(@Value("${tool.ffmpeg.dir:}") String ffmpegDir, ObjectMapper mapper) {
        this.ffmpegDir = ffmpegDir.isBlank() ? "" : Path.of(ffmpegDir.trim()).toAbsolutePath().toString();
        this.ffmpeg = FfmpegUtils.resolveExecutable(this.ffmpegDir);
        this.ffprobe = Path.of(ffmpeg).resolveSibling(ffmpeg.endsWith(".exe") ? "ffprobe.exe" : "ffprobe").toString();
        this.mapper = mapper;
    }

    String ffmpegDir() {
        return ffmpegDir;
    }

    /** source 由调用方管理，探测、转码等临时产物由返回的任务管理。 */
    public VideoDownload prepareUpload(Path source, String filename) throws IOException {
        VideoDownload job = new VideoDownload(Duration.ofMinutes(30));
        try {
            job.validateFile(source);
            Path video = playableVideo(job, source.toAbsolutePath());
            job.completeUpload(video, filename);
            return job;
        } catch (IOException | RuntimeException e) {
            job.close();
            throw e;
        }
    }

    Path playableVideo(VideoDownload job, Path source) throws IOException {
        List<String> probe = new ArrayList<>();
        probe.add(ffprobe);
        probe.addAll(INPUT_OPTIONS);
        probe.addAll(List.of("-show_entries",
                "format=format_name,duration:format_tags=major_brand:stream=codec_type,codec_name,pix_fmt,width,height:stream_disposition=attached_pic",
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
        JsonNode format = media.path("format");
        boolean mp4 = source.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".mp4")
                && format.path("format_name").asText().contains("mp4")
                && !format.path("tags").path("major_brand").asText().strip().equals("qt");
        if (copyVideo && copyAudio && mp4) return source;

        // 换容器无法改变编码。只转换浏览器不兼容的轨道，避免重复编码和画质损耗。
        Path output = job.path("playable.mp4");
        List<String> convert = new ArrayList<>(List.of(ffmpeg, "-nostdin"));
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

    JsonNode readJson(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 256 * 1024) throw VideoDownload.invalidVideo();
        try {
            JsonNode result = mapper.readTree(path.toFile());
            if (result == null || !result.isObject()) throw VideoDownload.invalidVideo();
            return result;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw VideoDownload.invalidVideo();
        }
    }
}
