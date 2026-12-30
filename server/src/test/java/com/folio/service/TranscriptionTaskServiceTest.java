package com.folio.service;

import com.folio.dto.TaskStage;
import com.folio.dto.TaskStatus;
import com.folio.dto.TimedTranscript;
import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;
import com.folio.entity.MediaFile;
import com.folio.mapper.MediaFileMapper;
import com.folio.utils.MinioUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TranscriptionTaskServiceTest {
    @Test
    void savedTranscriptRemainsReadableWhenRuntimeStateIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("transcription:state:7")).thenThrow(new IllegalStateException("Redis unavailable"));
        MediaFile media = new MediaFile(); media.setId(7L); media.setTranscriptText("saved transcript");
        TranscriptionTaskService service = new TranscriptionTaskService(mock(MediaFileMapper.class),
                mock(VideoTranscriptionService.class), mock(MediaService.class), redis, mock(TaskEventService.class));

        assertEquals(TaskStatus.completed("saved transcript"), service.status(media));
        media.setTranscriptText(null);
        assertThrows(IllegalStateException.class, () -> service.status(media));
    }

    @Test
    void activeRetranscriptionTakesPrecedenceOverOldTextAndAnOrphanedStateIsNotForeverBusy() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("transcription:state:7")).thenReturn("PROCESSING");
        when(redis.hasKey("transcription:active:7")).thenReturn(true);
        MediaFile media = new MediaFile(); media.setId(7L); media.setTranscriptText("previous transcript");
        TranscriptionTaskService service = new TranscriptionTaskService(mock(MediaFileMapper.class),
                mock(VideoTranscriptionService.class), mock(MediaService.class), redis, mock(TaskEventService.class));
        assertEquals(TaskStatus.State.PROCESSING, service.status(media).state());
        when(values.get("transcription:state:7")).thenReturn("COMPLETED");
        assertEquals(TaskStatus.State.COMPLETED, service.status(media).state());
        when(values.get("transcription:state:7")).thenReturn("QUEUED");
        when(redis.hasKey("transcription:active:7")).thenReturn(false);
        media.setTranscriptText(null);
        assertEquals(TaskStatus.State.FAILED, service.status(media).state());
    }

    @Test
    void transcriptionOnlyWritesTranscriptAndCannotRevertConcurrentAnalysis() {
        MediaFileMapper mapper = mock(MediaFileMapper.class);
        VideoTranscriptionService transcriber = mock(VideoTranscriptionService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        MinioUtils minio = mock(MinioUtils.class);
        MediaService media = new MediaService(mapper, redis, minio, new ObjectMapper(), checkpoints,
                mock(AgentTelemetry.class), mock(QdrantVectorStore.class), mock(VideoContextService.class));
        TaskEventService events = mock(TaskEventService.class);
        MediaFile oldSnapshot = new MediaFile();
        oldSnapshot.setId(7L);
        oldSnapshot.setUserId(3L);
        oldSnapshot.setAiSummary("old summary before concurrent analysis");
        oldSnapshot.setFilename("old-name.mp4");
        oldSnapshot.setFilePath("source");
        when(mapper.selectById(7L)).thenReturn(oldSnapshot);
        when(minio.internalReadableSource("source")).thenReturn("readable");
        var timed = new TimedTranscript(List.of(new TranscriptSegment(1240, 5300, "new transcript")), false);
        when(transcriber.transcribe("readable")).thenReturn(timed);
        when(mapper.updateById(any(MediaFile.class))).thenReturn(1);

        new TranscriptionTaskService(mapper, transcriber, media, redis, events).transcribe(7L);

        ArgumentCaptor<MediaFile> update = ArgumentCaptor.forClass(MediaFile.class);
        verify(mapper).updateById(update.capture());
        assertEquals(7L, update.getValue().getId());
        assertEquals("new transcript", update.getValue().getTranscriptText());
        assertNull(update.getValue().getAiSummary());
        assertNull(update.getValue().getFilename());
        verify(checkpoints).saveTranscript(7L, timed);
        verify(events).publishTranscription(7L, TaskStatus.completed("new transcript"), TaskStage.COMPLETED);
        verify(redis).delete("transcription:active:7");
    }

    @Test
    void statusUsesExistingSpeechWhenPlainTextIsMissingButNeverMasksAnActiveRetry() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        MediaService media = new MediaService(mock(MediaFileMapper.class), redis, mock(MinioUtils.class),
                new ObjectMapper(), checkpoints, mock(AgentTelemetry.class), mock(QdrantVectorStore.class),
                mock(VideoContextService.class));
        var transcriber = mock(VideoTranscriptionService.class);
        var service = new TranscriptionTaskService(mock(MediaFileMapper.class), transcriber, media,
                redis, mock(TaskEventService.class));
        MediaFile file = new MediaFile();
        file.setId(7L);
        var partial = new VideoContext("video", "", List.of(
                new VideoContext.VideoSegment(440, 1500, "语音", List.of("画面文字"), List.of()),
                new VideoContext.VideoSegment(2500, 3600, "第二句", List.of(), List.of())),
                List.of(), Set.of(VideoContext.Branch.ASR), List.of());
        when(checkpoints.loadContext(7L)).thenReturn(partial);
        assertEquals(TaskStatus.completed("语音\n第二句"), service.status(file));
        when(values.get("transcription:state:7")).thenReturn("FAILED");
        assertEquals(TaskStatus.State.FAILED, service.eventStatus(file).state());
        assertEquals(TaskStatus.completed("语音\n第二句"), service.status(file));
        when(values.get("transcription:state:7")).thenReturn("PROCESSING");
        when(redis.hasKey("transcription:active:7")).thenReturn(true);
        assertEquals(TaskStatus.State.PROCESSING, service.status(file).state());
        verifyNoInteractions(transcriber);
    }

    @Test
    void failedDatabaseLookupReleasesTheActiveFlagAndReportsFailure() {
        MediaFileMapper mapper = mock(MediaFileMapper.class);
        when(mapper.selectById(7L)).thenThrow(new IllegalStateException("DB unavailable"));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        TaskEventService events = mock(TaskEventService.class);
        TranscriptionTaskService service = new TranscriptionTaskService(mapper,
                mock(VideoTranscriptionService.class), mock(MediaService.class), redis, events);

        assertDoesNotThrow(() -> service.transcribe(7L));
        verify(redis).delete("transcription:active:7");
        verify(events).publishTranscription(eq(7L),
                argThat(status -> status.state() == TaskStatus.State.FAILED), eq(TaskStage.FAILED));
    }
}
