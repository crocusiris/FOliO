package com.folio.service;

import com.folio.common.ErrorCode;
import com.folio.entity.MediaFile;
import com.folio.exception.BusinessException;
import com.folio.utils.MinioUtils;
import com.folio.utils.VideoDownload;
import com.folio.utils.VideoPlayback;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChunkUploadServiceTest {
    private static final String UPLOAD_ID = "1bd4f411-f4d2-4e4b-8b6e-07e032ae3bd2";
    private static final String KEY = "upload:chunked:" + UPLOAD_ID;
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
    private final SetOperations<String, String> sets = mock(SetOperations.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final MinioUtils minio = mock(MinioUtils.class);
    private final MediaService mediaService = mock(MediaService.class);
    private final RedissonClient redisson = mock(RedissonClient.class);
    private final Map<String, String> receipts = new HashMap<>();
    private final MediaFile media = new MediaFile();
    private final VideoPlayback playback = mock(VideoPlayback.class);
    private final VideoDownload prepared = mock(VideoDownload.class);
    private ChunkUploadService service;

    @BeforeEach
    void setUp() throws Exception {
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.opsForSet()).thenReturn(sets);
        when(redis.opsForValue()).thenReturn(values);
        Map<Object, Object> metadata = new HashMap<>(Map.of(
                "filename", "sample.mp4", "totalChunks", "2", "userId", "7"));
        when(hashes.entries(KEY)).thenReturn(metadata);
        when(sets.members(KEY + ":parts")).thenReturn(Set.of("0", "1"));
        // Model Redis deletions so a test observes the actual post-merge status.
        doAnswer(call -> {
            for (Object key : call.getArgument(0, java.util.Collection.class)) {
                if (KEY.equals(key)) metadata.clear();
            }
            return 1L;
        }).when(redis).delete(anyCollection());
        when(values.get(anyString())).thenAnswer(call -> receipts.get(call.getArgument(0)));
        doAnswer(call -> {
            receipts.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
        RLock lock = mock(RLock.class);
        when(redisson.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        doAnswer(call -> {
            call.getArgument(1, OutputStream.class).write(new byte[]{1, 2, 3});
            return null;
        }).when(minio).copyObjectTo(anyString(), any(OutputStream.class));
        when(playback.prepareUpload(any(Path.class), eq("sample.mp4"))).thenAnswer(call -> {
            Path merged = call.getArgument(0);
            assertArrayEquals(new byte[]{1, 2, 3, 1, 2, 3}, Files.readAllBytes(merged));
            when(prepared.video()).thenReturn(merged);
            return prepared;
        });
        when(prepared.filename()).thenReturn("sample.mp4");
        when(minio.uploadObject(endsWith(".mp4"), any(), eq(6L), eq("video/mp4"))).thenAnswer(call -> {
            assertEquals(6, call.getArgument(1, InputStream.class).readAllBytes().length);
            return "http://localhost:9000/media/sample.mp4";
        });
        media.setId(42L);
        media.setUserId(7L);
        when(mediaService.saveUploadedMedia(anyString(), anyString(), eq(7L), anyString())).thenReturn(media);
        when(mediaService.requireOwnedMedia(42L, 7L)).thenReturn(media);
        service = new ChunkUploadService(redis, redisson, minio, mediaService,
                new MediaIngestService(minio, null, mediaService, playback));
    }

    @Test
    void lostCompletionResponseCanResumeWithoutUploadingOrSavingTwice() throws Exception {
        assertSame(media, service.complete(UPLOAD_ID, 7L));
        assertEquals(Set.of(0, 1), service.uploadedChunks(UPLOAD_ID, 7L));
        assertSame(media, service.complete(UPLOAD_ID, 7L));

        verify(mediaService, times(1)).saveUploadedMedia(anyString(), anyString(), eq(7L), anyString());
        verify(playback, times(1)).prepareUpload(any(), eq("sample.mp4"));
        verify(prepared).close();
        assertFalse(Files.exists(prepared.video()));
        verify(redis).expire(KEY, 1, TimeUnit.DAYS);
        verify(redis).expire(KEY + ":parts", 1, TimeUnit.DAYS);
        verify(minio).removeObject("chunk-uploads/" + UPLOAD_ID + "/part-0");
        verify(minio).removeObject("chunk-uploads/" + UPLOAD_ID + "/part-1");
    }

    @Test
    void completedUploadIgnoresLateChunkRetriesButKeepsOwnershipChecks() throws Exception {
        service.complete(UPLOAD_ID, 7L);
        MockMultipartFile chunk = new MockMultipartFile("file", new byte[]{1, 2, 3});
        service.uploadChunk(UPLOAD_ID, 0, 2, chunk, 7L);
        verify(minio, never()).uploadObject(startsWith("chunk-uploads/"), any(), anyLong(), anyString());
        assertThrows(SecurityException.class, () -> service.uploadedChunks(UPLOAD_ID, 8L));
        assertThrows(SecurityException.class, () -> service.uploadChunk(UPLOAD_ID, 0, 2, chunk, 8L));
    }

    @Test
    void failedConversionKeepsBothPartsForRetryAndDoesNotWriteAReceipt() throws Exception {
        doThrow(new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "ffmpeg 不可用"))
                .when(playback).prepareUpload(any(), anyString());
        assertThrows(BusinessException.class, () -> service.complete(UPLOAD_ID, 7L));
        verify(minio, never()).removeObject(anyString());
        verify(mediaService, never()).saveUploadedMedia(any(), any(), any(), any());
        assertTrue(receipts.isEmpty());
        assertEquals(Set.of(0, 1), service.uploadedChunks(UPLOAD_ID, 7L));

        doAnswer(call -> {
            when(prepared.video()).thenReturn(call.getArgument(0, Path.class));
            return prepared;
        }).when(playback).prepareUpload(any(), anyString());
        assertSame(media, service.complete(UPLOAD_ID, 7L));
        assertSame(media, service.complete(UPLOAD_ID, 7L));
        verify(mediaService).saveUploadedMedia(anyString(), anyString(), eq(7L), anyString());
    }

    @Test
    void temporaryObjectCleanupFailureStillAllowsCompletionRetry() throws Exception {
        doThrow(new IllegalStateException("storage temporarily unavailable"))
                .when(minio).removeObject(anyString());
        assertSame(media, service.complete(UPLOAD_ID, 7L));
        assertEquals(Set.of(0, 1), service.uploadedChunks(UPLOAD_ID, 7L));
        assertSame(media, service.complete(UPLOAD_ID, 7L));
        verify(mediaService, times(1)).saveUploadedMedia(anyString(), anyString(), eq(7L), anyString());
    }
}
