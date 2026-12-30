package com.folio.service;

import com.folio.dto.TimedTranscript;
import com.folio.dto.TranscriptSegment;
import com.folio.utils.AliyunAsrUtils;
import com.folio.utils.AliyunAsrUtils.TimedText;
import com.folio.utils.FfmpegUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class SegmentedTranscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SegmentedTranscriptionService.class);
    private static final int SEGMENT_SECONDS = 60;
    private static final long SEGMENT_MS = SEGMENT_SECONDS * 1_000L;

    private final AliyunAsrUtils aliyunAsrUtils;
    private final FfmpegUtils ffmpegUtils;
    private final AgentTelemetry telemetry;

    @Autowired
    public SegmentedTranscriptionService(AliyunAsrUtils aliyunAsrUtils,
                                         FfmpegUtils ffmpegUtils,
                                         AgentTelemetry telemetry) {
        this.aliyunAsrUtils = aliyunAsrUtils;
        this.ffmpegUtils = ffmpegUtils;
        this.telemetry = telemetry;
    }

    public SegmentedTranscriptionService(AliyunAsrUtils aliyunAsrUtils, AgentTelemetry telemetry) {
        this(aliyunAsrUtils, new FfmpegUtils(""), telemetry);
    }

    public List<TranscriptSegment> transcribe(String videoPath, Path audioDir, String traceId) throws Exception {
        return transcribe(videoPath, audioDir, traceId, () -> {});
    }

    List<TranscriptSegment> transcribe(String videoPath, Path audioDir, String traceId,
                                       Runnable onPartialFailure) throws Exception {
        Files.createDirectories(audioDir);
        Path outputPattern = audioDir.resolve("audio_%03d.wav");
        ffmpegUtils.segmentAudioToWav(videoPath, outputPattern, SEGMENT_SECONDS);

        List<Path> audioFiles;
        try (var paths = Files.list(audioDir)) {
            audioFiles = paths.filter(Files::isRegularFile).sorted().toList();
        }

        List<TranscriptSegment> result = new ArrayList<>();
        int failedSegments = 0;
        RuntimeException lastSegmentError = null;
        for (int i = 0; i < audioFiles.size(); i++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("ASR 分片转写已取消");
            }
            Path audioFile = audioFiles.get(i);
            try {
                telemetry.increment(traceId, "asrCalls", 1);
                result.addAll(placeOnTimeline(
                        i * SEGMENT_MS, SEGMENT_MS, aliyunAsrUtils.transcribeWithRetry(audioFile.toString())));
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("ASR 分片转写已取消");
                }
                failedSegments++;
                lastSegmentError = e;
                telemetry.increment(traceId, "asrSegmentFailures", 1);
                log.warn("asr_segment_failed segment={} file={}", i, audioFile.getFileName(), e);
            }
        }
        if (result.isEmpty() && failedSegments > 0) {
            // 必须带上 cause：AliyunAsrUtils 已经区分了「429/5xx 可重试」与「4xx 请求本身有问题」，
            // 这里若丢掉原因，消费者只能看到一个笼统的 IllegalStateException，
            // 于是参数错误也会被当成抖动反复重试整条 ASR+LLM 流水线。
            throw new IllegalStateException("所有 ASR 分片均处理失败", lastSegmentError);
        }
        if (failedSegments > 0) onPartialFailure.run();
        return result;
    }

    /**
     * 把一个切片内的句级时间平移到整段视频上。接口没给时间时，才退回用切片起点，
     * 这样后一分钟的内容不会和第一分钟一样被记成 0:00。
     */
    static List<TranscriptSegment> placeOnTimeline(long offsetMs, long chunkMs, List<TimedText> pieces) {
        List<TranscriptSegment> placed = new ArrayList<>();
        if (pieces == null) return placed;
        for (TimedText piece : pieces) {
            if (piece.text() == null || piece.text().isBlank()) continue;
            long start = piece.hasTiming() ? offsetMs + Math.round(piece.startSeconds() * 1000) : offsetMs;
            long end = piece.hasTiming() ? offsetMs + Math.round(piece.endSeconds() * 1000) : offsetMs + chunkMs;
            if (end <= start) end = start + 1;
            placed.add(new TranscriptSegment(start, end, piece.text()));
        }
        return placed;
    }

    public TimedTranscript transcribe(String videoPath) {
        Path workDir = Path.of(System.getProperty("java.io.tmpdir"), "transcription-" + UUID.randomUUID());
        try {
            AtomicBoolean incomplete = new AtomicBoolean();
            var segments = transcribe(videoPath, workDir, null, () -> incomplete.set(true));
            segments.sort(Comparator.comparingLong(TranscriptSegment::startMs));
            return new TimedTranscript(segments, incomplete.get());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("视频转写失败", e);
        } finally {
            deleteDirectory(workDir);
        }
    }

    private void deleteDirectory(Path directory) {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception e) {
                    log.warn("transcription_temporary_file_cleanup_failed path={}", path, e);
                }
            });
        } catch (Exception e) {
            log.warn("transcription_temporary_directory_cleanup_failed path={}", directory, e);
        }
    }
}
