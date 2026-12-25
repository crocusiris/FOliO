package com.folio.service;

import com.folio.entity.MediaFile;
import com.folio.utils.MinioUtils;
import com.folio.utils.VideoDownload;
import com.folio.utils.YtDlpUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class MediaIngestService {
    private final MinioUtils minioUtils;
    private final YtDlpUtils ytDlpUtils;
    private final MediaService mediaService;

    public MediaIngestService(MinioUtils minioUtils, YtDlpUtils ytDlpUtils, MediaService mediaService) {
        this.minioUtils = minioUtils;
        this.ytDlpUtils = ytDlpUtils;
        this.mediaService = mediaService;
    }

    public MediaFile ingestFile(MultipartFile file, Long userId) throws Exception {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("上传文件不能为空");
        String name = mediaService.normalizeVideoFilename(file.getOriginalFilename());
        String type = file.getContentType() == null ? "application/octet-stream" : file.getContentType();
        try (InputStream input = file.getInputStream()) {
            return store(name, input, file.getSize(), type, userId);
        }
    }

    public MediaFile ingestUrl(String url, Long userId) throws Exception {
        try (VideoDownload download = ytDlpUtils.downloadVideo(url);
             InputStream input = Files.newInputStream(download.video())) {
            return store(download.filename(), input, Files.size(download.video()), "video/mp4", userId);
        }
    }

    // MinIO 在 putObject 返回前消费输入流，同步计算已有的内容指纹，避免再次从磁盘读取整段视频。
    private MediaFile store(String name, InputStream input, long size, String type, Long userId) throws Exception {
        String suffix = name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT);
        MessageDigest digest = MessageDigest.getInstance("MD5");
        String url = minioUtils.uploadObject(UUID.randomUUID() + suffix, new DigestInputStream(input, digest), size, type);
        return mediaService.saveUploadedMedia(name, url, userId, HexFormat.of().formatHex(digest.digest()));
    }
}
