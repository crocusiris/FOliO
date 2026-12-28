package com.folio.service;

import com.folio.dto.AgentState;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoEvidenceHit;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class LongVideoContextService {

    private static final int MAX_CONTEXT_CHARS = 24_000;

    private final AgentTelemetry telemetry;
    private final AgentCheckpointService checkpointService;
    private final VideoChunkingService chunkingService;
    private final VideoEvidenceRetrievalService retrievalService;

    public LongVideoContextService(AgentTelemetry telemetry,
                                   AgentCheckpointService checkpointService,
                                   VideoChunkingService chunkingService,
                                   VideoEvidenceRetrievalService retrievalService) {
        this.telemetry = telemetry;
        this.checkpointService = checkpointService;
        this.chunkingService = chunkingService;
        this.retrievalService = retrievalService;
    }

    public VideoContext selectRelevant(VideoContext context) {
        return selectRelevant(null, context);
    }

    public VideoContext selectRelevant(Long mediaId, VideoContext context) {
        return selectRelevant(mediaId, context, WholeVideoOverview.requested(context));
    }

    private VideoContext selectRelevant(Long mediaId, VideoContext context, boolean overview) {
        if (context.segments().isEmpty()
                || context.segments().stream().allMatch(s -> s.endMs() <= VideoChunkingService.CHUNK_MS)) {
            return withinBudget(context, context.segments());
        }

        List<VideoChunk> chunks = resolveChunks(mediaId, context.segments());
        if (overview) {
            telemetry.incrementCurrent("retrievalChunks", chunks.size());
            return overview(context, chunks, List.of(), List.of());
        }
        List<VideoContext.VideoSegment> selectedSegments =
                retrievalService.retrieve(mediaId, context.userGoal(), chunks);
        return withinBudget(context, selectedSegments);
    }

    private VideoContext overview(VideoContext context, List<VideoChunk> chunks, List<Long> requiredTimes,
                                  List<VideoContext.VideoSegment> matches) {
        var selection = WholeVideoOverview.select(chunks, MAX_CONTEXT_CHARS, requiredTimes, matches);
        telemetry.valueCurrent("overviewChunks", selection.availableChunks());
        telemetry.valueCurrent("overviewSelectedChunks", selection.selectedChunks());
        telemetry.valueCurrent("overviewCoverage", selection.availableChunks() == 0 ? 0
                : (double) selection.selectedChunks() / selection.availableChunks());
        telemetry.incrementCurrent("contextSegmentsDropped", context.segments().size() - selection.segments().size());
        telemetry.valueCurrent("contextChars", selection.segments().stream().mapToInt(WholeVideoOverview::length).sum());
        return context.withSegments(selection.segments());
    }

    public List<VideoEvidenceHit> searchEvidence(Long mediaId, VideoContext context) {
        if (context.segments().isEmpty()) return List.of();
        List<VideoChunk> chunks = resolveChunks(mediaId, context.segments());
        return retrievalService.search(mediaId, context.userGoal(), chunks);
    }

    public VideoContext refineForCritique(Long mediaId,
                                          VideoContext fullContext,
                                          VideoContext selectedContext,
                                          AgentState.CriticResult critique) {
        Map<String, VideoContext.VideoSegment> segments = new LinkedHashMap<>();
        List<Long> requiredTimestamps = critique == null ? List.of() : critique.requiredTimestamps();
        if (WholeVideoOverview.requested(fullContext)) {
            List<VideoChunk> chunks = resolveChunks(mediaId, fullContext.segments());
            List<VideoContext.VideoSegment> matches = retrievalService.retrieve(
                    mediaId, critiqueQuery(fullContext.userGoal(), critique), chunks);
            // Critic 指定的证据优先，但仍为其他章节预留名额。
            return overview(fullContext, chunks, requiredTimestamps, matches);
        }
        fullContext.segments().stream()
                .filter(segment -> requiredTimestamps.stream().anyMatch(timestamp ->
                        nearSegment(timestamp, segment)))
                .forEach(segment -> segments.put(segmentKey(segment), segment));

        String critiqueQuery = critiqueQuery(fullContext.userGoal(), critique);
        VideoContext retryContext = selectRelevant(mediaId,
                fullContext.withGoal(critiqueQuery), false);
        retryContext.segments().forEach(segment -> segments.putIfAbsent(segmentKey(segment), segment));
        selectedContext.segments().forEach(segment -> segments.putIfAbsent(segmentKey(segment), segment));
        return withinBudget(fullContext, new ArrayList<>(segments.values()));
    }

    private String critiqueQuery(String goal, AgentState.CriticResult critique) {
        if (critique == null) return goal;
        return String.join("\n",
                goal,
                String.join(" ", critique.feedback() == null ? List.of() : critique.feedback()),
                String.join(" ", critique.missingRequirements() == null ? List.of() : critique.missingRequirements()),
                String.join(" ", critique.unsupportedClaims() == null ? List.of() : critique.unsupportedClaims()));
    }

    private String segmentKey(VideoContext.VideoSegment segment) {
        return segment.startMs() + ":" + segment.endMs();
    }

    private VideoContext withinBudget(VideoContext context,
                                      List<VideoContext.VideoSegment> candidates) {
        List<VideoContext.VideoSegment> selected = new ArrayList<>();
        int usedChars = 0;
        for (VideoContext.VideoSegment segment : candidates) {
            int remaining = MAX_CONTEXT_CHARS - usedChars;
            if (remaining == 0) break;
            if (!selected.isEmpty() && WholeVideoOverview.length(segment) > remaining) continue;
            VideoContext.VideoSegment kept = WholeVideoOverview.limit(segment, remaining);
            selected.add(kept);
            usedChars += WholeVideoOverview.length(kept);
        }
        telemetry.incrementCurrent("contextSegmentsDropped", candidates.size() - selected.size());
        telemetry.valueCurrent("contextChars", usedChars);
        selected.sort(Comparator.comparingLong(VideoContext.VideoSegment::startMs));
        return context.withSegments(selected);
    }

    private boolean nearSegment(long timestamp, VideoContext.VideoSegment segment) {
        long margin = Math.max(60_000L, segment.endMs() - segment.startMs());
        return timestamp >= Math.max(0, segment.startMs() - margin)
                && timestamp < segment.endMs() + margin;
    }

    private List<VideoChunk> resolveChunks(Long mediaId,
                                           List<VideoContext.VideoSegment> segments) {
        List<VideoChunk> chunks = mediaId == null ? null : checkpointService.loadChunks(mediaId);
        if (chunks != null && !chunks.isEmpty()) {
            // ASR/OCR 补跑后，同一 mediaId 的上下文可能变更。不能让旧分块覆盖新增原文。
            List<VideoContext.VideoSegment> ordered = segments.stream()
                    .sorted(Comparator.comparingLong(VideoContext.VideoSegment::startMs)).toList();
            if (chunks.stream().flatMap(chunk -> chunk.rawSegments().stream()).toList().equals(ordered)) {
                telemetry.incrementCurrent("chunkCheckpointHits", 1);
                return chunks;
            }
            telemetry.incrementCurrent("staleChunkCheckpoints", 1);
        }

        chunks = chunkingService.build(segments);
        if (mediaId != null) {
            checkpointService.saveChunks(mediaId, chunks);
            retrievalService.index(mediaId, chunks);
        }
        return chunks;
    }

}
