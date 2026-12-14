package com.folio.utils;

import io.minio.MinioClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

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
    void sourcesOutsideTheBucketAreReturnedUnchanged() {
        MinioUtils minio = new MinioUtils(mock(MinioClient.class), "media", "http://minio:9000",
                "", "access-key", "secret-key");

        assertThat(minio.readableSource("https://www.bilibili.com/video/BV1")).isEqualTo("https://www.bilibili.com/video/BV1");
    }
}
