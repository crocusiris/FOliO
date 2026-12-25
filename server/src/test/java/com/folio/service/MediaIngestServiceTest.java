package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.entity.MediaFile;
import com.folio.mapper.MediaFileMapper;
import com.folio.utils.MinioUtils;
import com.folio.utils.VideoDownload;
import com.folio.utils.YtDlpUtils;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MediaIngestServiceTest {
    @TempDir Path dir;
    private final MinioClient client = mock(MinioClient.class);
    private final MinioUtils minio = new MinioUtils(client, "videos", "http://storage", "", "", "");
    private final MediaFileMapper mapper = mock(MediaFileMapper.class);
    private final MediaService media = new MediaService(mapper, mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS),
            minio, new ObjectMapper(), null, null, null, null);
    private final YtDlpUtils downloader = mock(YtDlpUtils.class);
    private final MediaIngestService ingest = new MediaIngestService(minio, downloader, media);

    @Test void storesDownloadedTitleOwnerAndHashAndReleasesTheDownload() throws Exception {
        var download = fixture();
        consumeObject();
        var file = ingest.ingestUrl("link", 42L);
        assertEquals("课程.mp4", file.getFilename());
        assertEquals(42L, file.getUserId());
        assertEquals("COMPLETED", file.getStatus());
        assertEquals("900150983cd24fb0d6963f7d28e17f72", file.getContentHash());
        assertTrue(file.getFilePath().matches("http://storage/videos/[0-9a-f-]+\\.mp4"));
        verify(mapper).insert(file);
        verify(download).close();
    }

    @Test void directMultipartUploadsOnlyOpenTheInputOnce() throws Exception {
        consumeObject();
        var input = spy(new MockMultipartFile("file", "dir/lesson.MP4", "video/mp4", "abc".getBytes()));
        var file = ingest.ingestFile(input, 7L);
        assertEquals("lesson.MP4", file.getFilename());
        assertEquals("900150983cd24fb0d6963f7d28e17f72", file.getContentHash());
        verify(input, times(1)).getInputStream();
    }

    @Test void storageFailureDoesNotInsertMediaOrLeakTheDownload() throws Exception {
        var download = fixture();
        when(client.putObject(any())).thenThrow(new IOException("failed"));
        assertThrows(IOException.class, () -> ingest.ingestUrl("link", 42L));
        verifyNoInteractions(mapper);
        verify(download).close();
    }

    @Test void databaseFailureRollsBackExactlyTheUploadedObject() throws Exception {
        var download = fixture();
        consumeObject();
        when(mapper.insert(any(MediaFile.class))).thenThrow(new IllegalStateException("failed"));
        assertThrows(IllegalStateException.class, () -> ingest.ingestUrl("link", 42L));
        var put = ArgumentCaptor.forClass(PutObjectArgs.class);
        var remove = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).putObject(put.capture());
        verify(client).removeObject(remove.capture());
        assertEquals(put.getValue().object(), remove.getValue().object());
        verify(download).close();
    }

    private VideoDownload fixture() throws IOException {
        VideoDownload download = mock(VideoDownload.class);
        when(download.video()).thenReturn(Files.writeString(dir.resolve("source.mp4"), "abc"));
        when(download.filename()).thenReturn("课程.mp4");
        when(downloader.downloadVideo("link")).thenReturn(download);
        return download;
    }

    private void consumeObject() throws Exception {
        when(client.putObject(any())).thenAnswer(call -> {
            PutObjectArgs args = call.getArgument(0);
            assertEquals("video/mp4", args.contentType());
            assertEquals(3, args.objectSize());
            assertArrayEquals("abc".getBytes(), args.stream().readAllBytes());
            return null;
        });
    }
}
