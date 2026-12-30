package com.folio.service;

import com.folio.dto.TimedTranscript;
import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;
import com.folio.entity.MediaFile;
import com.folio.mapper.MediaFileMapper;
import com.folio.utils.MinioUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaServiceTest {
    @Test
    void onlyCompatibleSpeechCanSupplyTimingForAnExistingTranscript() {
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        MediaService service = new MediaService(mock(MediaFileMapper.class), mock(StringRedisTemplate.class),
                mock(MinioUtils.class), new ObjectMapper(), checkpoints, mock(AgentTelemetry.class),
                mock(QdrantVectorStore.class), mock(VideoContextService.class));
        MediaFile media = new MediaFile();
        media.setId(7L);
        media.setTranscriptText("旧版纯文本");
        assertTrue(service.findTranscript(media).isEmpty());
        var context = new VideoContext("private-url", "goal", List.of(
                new VideoContext.VideoSegment(0, 110, "", List.of("OCR"), List.of("frame.png")),
                new VideoContext.VideoSegment(2500, 3530, "原声", List.of("页面"), List.of())),
                List.of(), Set.of(VideoContext.Branch.OCR), List.of());
        when(checkpoints.loadContext(7L)).thenReturn(context);
        assertTrue(service.findTranscript(media).isEmpty());
        media.setTranscriptText("原声");
        assertEquals(new TimedTranscript(List.of(new TranscriptSegment(2500, 3530, "原声")), false),
                service.findTranscript(media).orElseThrow());

        var standalone = new TimedTranscript(List.of(new TranscriptSegment(340, 1350, "原声")), false);
        when(checkpoints.loadTranscript(7L)).thenReturn(standalone);
        assertEquals(standalone, service.findTranscript(media).orElseThrow());
        media.setTranscriptText("另一个版本");
        assertTrue(service.findTranscript(media).isEmpty());
    }

    @Test
    void partialTranscriptsSurviveUntilCompleteAnalysisWithoutOverwritingIt() {
        MediaFileMapper mapper = mock(MediaFileMapper.class);
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        MediaService service = new MediaService(mapper, mock(StringRedisTemplate.class), mock(MinioUtils.class),
                new ObjectMapper(), checkpoints, mock(AgentTelemetry.class),
                mock(QdrantVectorStore.class), mock(VideoContextService.class));
        var partial = new TimedTranscript(List.of(new TranscriptSegment(2510, 3530, "部分语音")), true);
        MediaFile media = new MediaFile();
        media.setId(7L);
        when(mapper.selectOne(any())).thenReturn(media);
        assertTrue(service.saveTranscript(7L, partial));
        verify(checkpoints).saveTranscript(7L, partial);
        when(checkpoints.loadTranscript(7L)).thenReturn(partial);
        assertEquals(partial, service.findTranscript(media).orElseThrow());
        assertThrows(IllegalStateException.class, () -> service.saveTranscript(7L, partial));
        assertThrows(IllegalStateException.class, () -> service.saveTranscript(7L, TimedTranscript.EMPTY));

        media.setTranscriptText("完整语音");
        var context = new VideoContext("video", "", List.of(
                new VideoContext.VideoSegment(230, 3530, "完整语音", List.of(), List.of())));
        when(checkpoints.loadContext(7L)).thenReturn(context);
        assertEquals(context.transcript(), service.findTranscript(media).orElseThrow());
        assertThrows(IllegalStateException.class, () -> service.saveTranscript(7L, partial));
        verify(mapper, never()).updateById(any(MediaFile.class));

        when(mapper.selectOne(any())).thenReturn(null);
        assertFalse(service.saveTranscript(7L, partial));
        assertFalse(service.saveTranscript(7L, context.transcript()));
        verify(checkpoints, times(1)).saveTranscript(any(), any());
    }

    @Test
    void deletionAttemptsIndependentCleanupAndInvalidatesListAfterFailures() {
        MediaFileMapper mapper = mock(MediaFileMapper.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("media:list:v3:user:7:generation")).thenReturn("before");
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);
        QdrantVectorStore vectors = mock(QdrantVectorStore.class);
        VideoContextService contexts = mock(VideoContextService.class);
        MediaService service = new MediaService(mapper, redis, mock(MinioUtils.class),
                new ObjectMapper(), checkpoints, telemetry, vectors, contexts);
        MediaFile media = new MediaFile();
        media.setId(42L);
        media.setUserId(7L);
        when(mapper.selectById(42L)).thenReturn(media);
        when(redis.delete(anyCollection())).thenThrow(new IllegalStateException("Redis unavailable"));
        doThrow(new IllegalStateException("frame cleanup failed")).when(contexts).deleteEvidenceFrames(null);
        doThrow(new IllegalStateException("telemetry unavailable")).when(telemetry).deleteTask(42L);

        assertDoesNotThrow(() -> service.deleteOwnedMedia(42L, 7L));

        verify(mapper).deleteById(42L);
        verify(checkpoints).deleteMedia(42L);
        verify(vectors).deleteMedia(42L);
        verify(redis).delete("media:list:v3:user:7:before");
    }

    @Test
    void aListQueryFinishingAfterDeletionCannotRestoreTheOldCacheForFutureReaders() {
        MediaFileMapper mapper = mock(MediaFileMapper.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        Map<String, String> cache = new HashMap<>();
        when(values.get(anyString())).thenAnswer(call -> cache.get(call.getArgument(0)));
        when(values.setIfAbsent(anyString(), anyString()))
                .thenAnswer(call -> cache.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        doAnswer(call -> { cache.put(call.getArgument(0), call.getArgument(1)); return null; })
                .when(values).set(anyString(), anyString());
        doAnswer(call -> { cache.put(call.getArgument(0), call.getArgument(1)); return null; })
                .when(values).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
        when(redis.delete(anyString())).thenAnswer(call -> cache.remove(call.getArgument(0)) != null);
        MediaService service = new MediaService(mapper, redis, mock(MinioUtils.class), new ObjectMapper(),
                mock(AgentCheckpointService.class), mock(AgentTelemetry.class),
                mock(QdrantVectorStore.class), mock(VideoContextService.class));
        MediaFile deleted = new MediaFile(); deleted.setId(42L);
        when(mapper.selectList(any())).thenAnswer(call -> {
            service.invalidateUserList(7L);
            return List.of(deleted); // Snapshot was read just before the delete committed.
        }).thenReturn(List.of());

        assertEquals(1, service.listByUser(7L).size());
        assertTrue(service.listByUser(7L).isEmpty());
        assertTrue(service.listByUser(7L).isEmpty());
        verify(mapper, times(2)).selectList(any());
    }
}
