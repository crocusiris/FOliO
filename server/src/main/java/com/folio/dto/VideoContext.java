package com.folio.dto;

import java.util.List;
import java.util.Set;

/**
 * 将视频中的语音和画面信息按时间轴整理成 Agent 可消费的统一上下文。
 */
public record VideoContext(
        String source,
        String userGoal,
        List<VideoSegment> segments,
        List<Integer> waveform,
        Set<Branch> incompleteBranches,
        List<Picture> recoveryFrames
) {
    public enum Branch { ASR, OCR }
    // Only a degraded checkpoint needs the original frame times for a later merge with new speech.
    public record Picture(long timestampMs, String ocrText, String frameName) {}

    public VideoContext(String source, String userGoal, List<VideoSegment> segments, List<Integer> waveform) {
        this(source, userGoal, segments, waveform, Set.of(), List.of());
    }

    public VideoContext withSegments(List<VideoSegment> selection) {
        return new VideoContext(source, userGoal, selection, waveform, incompleteBranches, recoveryFrames);
    }

    public VideoContext withGoal(String goal) {
        return new VideoContext(source, goal, segments, waveform, incompleteBranches, recoveryFrames);
    }

    public VideoContext(String source, String userGoal, List<VideoSegment> segments) {
        this(source, userGoal, segments, List.of());
    }

    public VideoContext {
        if (source == null || source.isBlank()) throw new IllegalArgumentException("video source is required");
        userGoal = userGoal == null ? "" : userGoal.trim();
        incompleteBranches = incompleteBranches == null ? Set.of() : Set.copyOf(incompleteBranches);
        recoveryFrames = recoveryFrames == null || incompleteBranches.isEmpty() ? List.of() : List.copyOf(recoveryFrames);
        waveform = waveform == null ? List.of() : List.copyOf(waveform);
        segments = segments == null ? List.of() : List.copyOf(segments);
    }

    public record VideoSegment(
            long startMs,
            long endMs,
            String transcript,
            List<String> ocrTexts,
            List<String> evidenceFrames
    ) {
        public VideoSegment {
            if (startMs < 0 || endMs <= startMs) throw new IllegalArgumentException("invalid segment range");
            transcript = transcript == null ? "" : transcript.trim();
            ocrTexts = ocrTexts == null ? List.of() : List.copyOf(ocrTexts);
            evidenceFrames = evidenceFrames == null ? List.of() : List.copyOf(evidenceFrames);
        }
    }

    public TimedTranscript transcript() {
        return new TimedTranscript(segments.stream()
                .filter(segment -> !segment.transcript().isBlank())
                .map(segment -> new TranscriptSegment(segment.startMs(), segment.endMs(), segment.transcript()))
                .toList(), incompleteBranches.contains(Branch.ASR));
    }

    public String transcriptText() {
        return transcript().text();
    }
}
