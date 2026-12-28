package com.folio.service;

import com.folio.entity.MediaFile;
import com.folio.utils.MinioUtils;
import com.folio.utils.VideoDownload;
import com.folio.utils.VideoPlayback;
import com.folio.utils.YtDlpUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class MediaIngestService {
    private final MinioUtils minioUtils;
    private final YtDlpUtils ytDlpUtils;
    private final MediaService mediaService;
    private final VideoPlayback playback;

    public MediaIngestService(MinioUtils minioUtils, YtDlpUtils ytDlpUtils,
                              MediaService mediaService, VideoPlayback playback) {
        this.minioUtils = minioUtils;
        this.ytDlpUtils = ytDlpUtils;
        this.mediaService = mediaService;
        this.playback = playback;
    }

    public MediaFile ingestFile(MultipartFile file, Long userId) throws Exception {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("上传文件不能为空");
        String name = mediaService.normalizeVideoFilename(file.getOriginalFilename());
        Path source = Files.createTempFile("folio-upload-", name.substring(name.lastIndexOf('.')));
        try {
            file.transferTo(source);
            return ingestLocal(source, name, userId);
        } finally {
            Files.deleteIfExists(source);
        }
    }

    MediaFile ingestLocal(Path source, String name, Long userId) throws Exception {
        try (VideoDownload prepared = playback.prepareUpload(source, name)) {
            return store(prepared, userId);
        }
    }

    public MediaFile ingestUrl(String url, Long userId) throws Exception {
        try (VideoDownload download = ytDlpUtils.downloadVideo(url)) {
            return store(download, userId);
        }
    }

    // 所有入口的内容指纹都以最终写入 MinIO 的 MP4 为准，避免原文件与播放文件混用。
    private MediaFile store(VideoDownload prepared, Long userId) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        String url;
        try (var input = new DigestInputStream(Files.newInputStream(prepared.video()), digest)) {
            url = minioUtils.uploadObject(UUID.randomUUID() + ".mp4", input, Files.size(prepared.video()), "video/mp4");
        }
        return mediaService.saveUploadedMedia(prepared.filename(), url, userId, HexFormat.of().formatHex(digest.digest()));
    }
}
