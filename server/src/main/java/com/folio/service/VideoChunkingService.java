package com.folio.service;

import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.llm.VideoAgentModel;
import com.folio.llm.EmbeddingClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 将长视频整理成可持久化、可检索的五分钟知识块。 */
@Service
public class VideoChunkingService {

    private static final long CHUNK_MS = 5 * 60 * 1000L;
    private static final int MAX_CONCURRENCY = 3;

    private final VideoAgentModel agentModel;
    private final EmbeddingClient embeddingClient;
    private final AgentTelemetry telemetry;
    private final int concurrency;

    public VideoChunkingService(VideoAgentModel agentModel,
                                EmbeddingClient embeddingClient,
                                AgentTelemetry telemetry) {
        this(agentModel, embeddingClient, telemetry, MAX_CONCURRENCY);
    }

    @Autowired
    VideoChunkingService(VideoAgentModel agentModel,
                         EmbeddingClient embeddingClient,
                         AgentTelemetry telemetry,
                         @Value("${folio.video.chunk-concurrency:3}") int concurrency) {
        this.agentModel = agentModel;
        this.embeddingClient = embeddingClient;
        this.telemetry = telemetry;
        this.concurrency = Math.max(1, Math.min(MAX_CONCURRENCY, concurrency));
    }

    public List<VideoChunk> build(List<VideoContext.VideoSegment> segments) {
        if (segments.isEmpty()) return List.of();

        List<VideoContext.VideoSegment> orderedSegments = segments.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingLong(VideoContext.VideoSegment::startMs))
                .toList();
        if (orderedSegments.isEmpty()) return List.of();

        List<ChunkInput> inputs = new ArrayList<>();
        for (long start = 0;
             start <= orderedSegments.get(orderedSegments.size() - 1).startMs();
             start += CHUNK_MS) {
            long end = start + CHUNK_MS;
            long chunkStart = start;
            List<VideoContext.VideoSegment> rawSegments = orderedSegments.stream()
                    .filter(segment -> segment.startMs() >= chunkStart && segment.startMs() < end)
                    .toList();
            if (!rawSegments.isEmpty()) inputs.add(new ChunkInput(start, end, rawSegments));
        }

        List<VideoChunk> chunks = new ArrayList<>(inputs.size());
        for (int from = 0; from < inputs.size(); from += concurrency) {
            List<ChunkInput> group = inputs.subList(from, Math.min(from + concurrency, inputs.size()));
            chunks.addAll(processGroup(group));
        }
        return chunks;
    }

    private List<VideoChunk> processGroup(List<ChunkInput> group) {
        String traceId = telemetry.currentTraceId();
        long deadlineNanos = AgentExecutionBudget.currentDeadlineNanos();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<VideoChunk>> tasks = group.stream()
                    .<Callable<VideoChunk>>map(input -> () -> processChunk(input, traceId, deadlineNanos))
                    .toList();
            List<Future<VideoChunk>> futures;
            try {
                futures = executor.invokeAll(tasks);
            } catch (InterruptedException e) {
                throw interrupted(e);
            }
            List<VideoChunk> results = new ArrayList<>(futures.size());
            for (Future<VideoChunk> future : futures) results.add(await(future));
            return results;
        }
    }

    private VideoChunk processChunk(ChunkInput input, String traceId, long deadlineNanos) {
        String previousTraceId = telemetry.currentTraceId();
        if (traceId == null) telemetry.clear();
        else telemetry.bind(traceId);
        try (AgentExecutionBudget.Scope ignored = AgentExecutionBudget.openAt(deadlineNanos)) {
            AgentExecutionBudget.check("视频分块");
            VideoChunk.ChunkSummary summary = summarize(input.segments());
            List<String> keywords = normalizeTexts(summary.keywords());
            String embeddingText = summary.segmentSummary() + "\n" + String.join(" ", keywords);
            return new VideoChunk(
                    input.startMs(),
                    input.endMs(),
                    summary.segmentSummary(),
                    keywords,
                    input.segments(),
                    embed(embeddingText));
        } finally {
            if (previousTraceId == null) telemetry.clear();
            else telemetry.bind(previousTraceId);
        }
    }

    private VideoChunk await(Future<VideoChunk> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            throw interrupted(e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) throw runtimeException;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("视频分块处理失败", cause);
        }
    }

    private IllegalStateException interrupted(InterruptedException e) {
        Thread.currentThread().interrupt();
        return new IllegalStateException("视频分块处理被中断", e);
    }

    private VideoChunk.ChunkSummary summarize(List<VideoContext.VideoSegment> segments) {
        try {
            return agentModel.summarizeChunk(segments);
        } catch (RuntimeException e) {
            rethrowIfUnrecoverable(e);
            telemetry.incrementCurrent("summaryFallbacks", 1);
            String rawText = segments.stream()
                    .map(segment -> segment.transcript() + " "
                            + String.join(" ", normalizeTexts(segment.ocrTexts())))
                    .filter(text -> !text.isBlank())
                    .collect(java.util.stream.Collectors.joining(" "));
            String summary = rawText.length() <= 500 ? rawText : rawText.substring(0, 500);
            return new VideoChunk.ChunkSummary(summary, List.of());
        }
    }

    private List<Double> embed(String text) {
        try {
            return embeddingClient.embed(text);
        } catch (RuntimeException e) {
            rethrowIfUnrecoverable(e);
            telemetry.incrementCurrent("embeddingFallbacks", 1);
            return List.of();
        }
    }

    private void rethrowIfUnrecoverable(RuntimeException e) {
        if (e instanceof AgentExecutionBudget.DeadlineExceededException
                || Thread.currentThread().isInterrupted()) throw e;
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw e;
            }
        }
    }

    private List<String> normalizeTexts(List<String> values) {
        if (values == null) return List.of();
        return values.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .distinct()
                .toList();
    }

    private record ChunkInput(long startMs, long endMs, List<VideoContext.VideoSegment> segments) {
    }
}
