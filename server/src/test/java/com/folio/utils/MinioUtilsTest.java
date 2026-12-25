package com.folio.utils;

import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MinioUtilsTest {

    @Test
    void playbackLinksAreSignedForTheBrowserReachableEndpoint() {
        MinioClient internal = mock(MinioClient.class);
        MinioUtils minio = new MinioUtils(internal, "media", "http://minio:9000",
                "http://localhost:9000/", "access-key", "secret-key");

        String url = minio.readableSource("http://minio:9000/media/videos/lesson.mp4");

        assertThat(url).startsWith("http://localhost:9000/media/videos/lesson.mp4?")
                .contains("X-Amz-Signature=");
        verifyNoInteractions(internal);
    }

    @Test
    void internalReadsStayOnTheContainerReachableEndpoint() {
        MinioClient internal = mock(MinioClient.class);
        MinioUtils minio = new MinioUtils(internal, "media", "http://minio:9000",
                "http://localhost:9000/", "access-key", "secret-key");

        String url = minio.internalReadableSource("http://minio:9000/media/videos/lesson.mp4");

        assertThat(url).startsWith("http://minio:9000/media/videos/lesson.mp4?")
                .contains("X-Amz-Signature=");
        verifyNoInteractions(internal);
    }

    @Test
    void sourcesOutsideTheBucketAreReturnedUnchanged() {
        MinioUtils minio = new MinioUtils(mock(MinioClient.class), "media", "http://minio:9000",
                "", "access-key", "secret-key");

        assertThat(minio.readableSource("https://www.bilibili.com/video/BV1")).isEqualTo("https://www.bilibili.com/video/BV1");
        assertThat(minio.internalReadableSource("https://www.bilibili.com/video/BV1")).isEqualTo("https://www.bilibili.com/video/BV1");
    }

    @Test
    void downloadManagedFileStreamsOnceToTargetDirectoryWithSuffix(@TempDir Path tempDir) throws Exception {
        MinioClient internal = mock(MinioClient.class);
        GetObjectResponse response = mock(GetObjectResponse.class);
        byte[] payload = "lecture-video-bytes".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream stream = new ByteArrayInputStream(payload);
        when(response.read(any(byte[].class))).thenAnswer(call -> stream.read(call.getArgument(0)));
        when(internal.getObject(any(GetObjectArgs.class))).thenReturn(response);

        MinioUtils minio = new MinioUtils(internal, "media", "http://minio:9000",
                "http://localhost:9000/", "access-key", "secret-key");

        Path target = minio.downloadManagedFile("http://minio:9000/media/videos/lesson.mp4", tempDir);

        assertThat(target).isEqualTo(tempDir.resolve("source.mp4"));
        assertThat(Files.readAllBytes(target)).isEqualTo(payload);

        ArgumentCaptor<GetObjectArgs> captor = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(internal).getObject(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo("media");
        assertThat(captor.getValue().object()).isEqualTo("videos/lesson.mp4");
        verify(response).close();
    }

    @Test
    void downloadManagedFileCleansUpPartialFileOnError(@TempDir Path tempDir) throws Exception {
        MinioClient internal = mock(MinioClient.class);
        GetObjectResponse response = mock(GetObjectResponse.class);
        AtomicInteger calls = new AtomicInteger();
        when(response.read(any(byte[].class))).thenAnswer(call -> {
            if (calls.getAndIncrement() == 0) {
                byte[] buffer = call.getArgument(0);
                byte[] chunk = "partial".getBytes(StandardCharsets.UTF_8);
                System.arraycopy(chunk, 0, buffer, 0, chunk.length);
                return chunk.length;
            }
            throw new IOException("connection reset");
        });
        when(internal.getObject(any(GetObjectArgs.class))).thenReturn(response);

        MinioUtils minio = new MinioUtils(internal, "media", "http://minio:9000",
                "", "access-key", "secret-key");

        assertThatThrownBy(() -> minio.downloadManagedFile("http://minio:9000/media/videos/lesson.mp4", tempDir))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("下载失败");
        assertThat(Files.exists(tempDir.resolve("source.mp4"))).isFalse();
    }

    @Test
    void downloadManagedFileRejectsUnmanagedSources(@TempDir Path tempDir) {
        MinioClient internal = mock(MinioClient.class);
        MinioUtils minio = new MinioUtils(internal, "media", "http://minio:9000",
                "", "access-key", "secret-key");

        assertThatThrownBy(() -> minio.downloadManagedFile("/tmp/already-local.mp4", tempDir))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(internal);
    }
}
