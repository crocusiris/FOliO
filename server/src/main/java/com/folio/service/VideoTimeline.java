package com.folio.service;

import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 把句级转写和关键帧按各自的真实时间排进 VideoContext。
 * 不再把一分钟里的所有证据折算到该分钟的起点，否则模型只能给每条证据标 0:00。
 */
final class VideoTimeline {

    record Frame(long timestampMs, String ocrText, String frameName) {
    }

    private VideoTimeline() {
    }

    static List<VideoContext.VideoSegment> assemble(List<TranscriptSegment> transcripts, List<Frame> frames) {
        List<TranscriptSegment> speeches = transcripts == null ? List.of() : transcripts;
        List<Frame> pictures = frames == null ? List.of() : frames;
        boolean[] used = new boolean[pictures.size()];
        List<VideoContext.VideoSegment> segments = new ArrayList<>();

        for (TranscriptSegment speech : speeches) {
            List<String> ocrTexts = new ArrayList<>();
            List<String> evidenceFrames = new ArrayList<>();
            for (int i = 0; i < pictures.size(); i++) {
                Frame frame = pictures.get(i);
                if (frame.timestampMs() < speech.startMs() || frame.timestampMs() >= speech.endMs()) continue;
                used[i] = true;
                if (frame.ocrText() != null && !frame.ocrText().isBlank()) ocrTexts.add(frame.ocrText());
                if (frame.frameName() != null && !frame.frameName().isBlank()) evidenceFrames.add(frame.frameName());
            }
            segments.add(new VideoContext.VideoSegment(
                    speech.startMs(), speech.endMs(), speech.text(), ocrTexts, evidenceFrames));
        }

        for (int i = 0; i < pictures.size(); i++) {
            if (used[i]) continue;
            Frame frame = pictures.get(i);
            // 没有落在任何一句语音里的画面单独成段，时间就是这一帧的时间。
            long endMs = frame.timestampMs() + 1_000;
            segments.add(new VideoContext.VideoSegment(
                    frame.timestampMs(),
                    endMs,
                    "",
                    frame.ocrText() == null || frame.ocrText().isBlank() ? List.of() : List.of(frame.ocrText()),
                    frame.frameName() == null || frame.frameName().isBlank() ? List.of() : List.of(frame.frameName())));
        }

        segments.sort(Comparator.comparingLong(VideoContext.VideoSegment::startMs));
        return segments;
    }
}
