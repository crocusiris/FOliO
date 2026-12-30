package com.folio.service;

import com.folio.dto.TranscriptSegment;
import com.folio.utils.AliyunAsrUtils;
import com.folio.utils.AliyunAsrUtils.TimedText;
import com.folio.utils.FfmpegUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SegmentedTranscriptionServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void transcribeSegmentsToWavAndPreservesTimelineOffsetsAndTelemetry() throws Exception {
        AliyunAsrUtils asr = mock(AliyunAsrUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);
        Path audioDir = tempDir.resolve("audio");

        doAnswer(call -> {
            Path pattern = call.getArgument(1);
            assertThat(pattern.getFileName().toString()).isEqualTo("audio_%03d.wav");
            Files.writeString(audioDir.resolve("audio_000.wav"), "wav0");
            Files.writeString(audioDir.resolve("audio_001.wav"), "wav1");
            return null;
        }).when(ffmpeg).segmentAudioToWav(eq("/tmp/source.mp4"), any(Path.class), eq(60));

        when(asr.transcribeWithRetry(audioDir.resolve("audio_000.wav").toString()))
                .thenReturn(List.of(new TimedText(1.0, 5.5, "第一分钟句子")));
        when(asr.transcribeWithRetry(audioDir.resolve("audio_001.wav").toString()))
                .thenReturn(List.of(new TimedText(2.0, 6.25, "第二分钟句子")));

        SegmentedTranscriptionService service = new SegmentedTranscriptionService(asr, ffmpeg, telemetry);
        List<TranscriptSegment> segments = service.transcribe("/tmp/source.mp4", audioDir, "trace-asr");

        assertThat(segments).containsExactly(
                new TranscriptSegment(1_000L, 5_500L, "第一分钟句子"),
                new TranscriptSegment(62_000L, 66_250L, "第二分钟句子")
        );
        verify(telemetry, times(2)).increment("trace-asr", "asrCalls", 1);
        verify(telemetry, never()).increment("trace-asr", "asrSegmentFailures", 1);
    }

    @Test
    void standaloneTranscriptionKeepsOffsetsAndReportsGapsToTheReader() throws Exception {
        AliyunAsrUtils asr = mock(AliyunAsrUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        doAnswer(call -> {
            Path folder = call.<Path>getArgument(1).getParent();
            Files.createFile(folder.resolve("audio_000.wav"));
            Files.createFile(folder.resolve("audio_001.wav"));
            return null;
        }).when(ffmpeg).segmentAudioToWav(eq("source"), any(Path.class), eq(60));
        when(asr.transcribeWithRetry(any(String.class)))
                .thenThrow(new IllegalStateException("missing chunk"))
                .thenReturn(List.of(new TimedText(4.125, 7.0, "后句"), new TimedText(0.1, 3.2, "前句")));

        var result = new SegmentedTranscriptionService(asr, ffmpeg, mock(AgentTelemetry.class))
                .transcribe("source");

        assertThat(result.incomplete()).isTrue();
        assertThat(result.text()).isEqualTo("前句\n后句");
        assertThat(result.segments()).containsExactly(
                new TranscriptSegment(60_100, 63_200, "前句"), new TranscriptSegment(64_125, 67_000, "后句"));
    }

    @Test
    void videoWithoutAudioDoesNotRequestSpeechRecovery() throws Exception {
        AliyunAsrUtils asr = mock(AliyunAsrUtils.class);
        Runnable partialFailure = mock(Runnable.class);
        SegmentedTranscriptionService service = new SegmentedTranscriptionService(
                asr, mock(FfmpegUtils.class), mock(AgentTelemetry.class));

        assertThat(service.transcribe("silent.mp4", tempDir, "trace-silent", partialFailure)).isEmpty();
        verifyNoInteractions(asr, partialFailure);
    }

    @Test
    void transcribeToleratesPartialFailureAndKeepsRootCauseWhenAllSegmentsFail() throws Exception {
        AliyunAsrUtils asr = mock(AliyunAsrUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);
        Path audioDir = tempDir.resolve("audio-partial");

        doAnswer(call -> {
            Files.writeString(audioDir.resolve("audio_000.wav"), "wav0");
            Files.writeString(audioDir.resolve("audio_001.wav"), "wav1");
            return null;
        }).when(ffmpeg).segmentAudioToWav(eq("/tmp/source.mp4"), any(Path.class), eq(60));

        IllegalArgumentException badRequest = new IllegalArgumentException("ASR request rejected with HTTP 400");
        when(asr.transcribeWithRetry(audioDir.resolve("audio_000.wav").toString())).thenThrow(badRequest);
        when(asr.transcribeWithRetry(audioDir.resolve("audio_001.wav").toString()))
                .thenReturn(List.of(new TimedText(0.0, 3.0, "恢复后的内容")));

        SegmentedTranscriptionService service = new SegmentedTranscriptionService(asr, ffmpeg, telemetry);
        Runnable partialFailure = mock(Runnable.class);
        List<TranscriptSegment> partial = service.transcribe(
                "/tmp/source.mp4", audioDir, "trace-partial", partialFailure);

        assertThat(partial).containsExactly(new TranscriptSegment(60_000L, 63_000L, "恢复后的内容"));
        verify(partialFailure).run();
        verify(telemetry, times(1)).increment("trace-partial", "asrSegmentFailures", 1);

        when(asr.transcribeWithRetry(audioDir.resolve("audio_001.wav").toString())).thenThrow(badRequest);
        assertThatThrownBy(() -> service.transcribe("/tmp/source.mp4", audioDir, "trace-all-fail"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("所有 ASR 分片均处理失败")
                .hasCause(badRequest);
    }
}
