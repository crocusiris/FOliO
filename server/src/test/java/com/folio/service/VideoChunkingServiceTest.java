package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.llm.EmbeddingClient;
import com.folio.llm.VideoAgentModel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VideoChunkingServiceTest {

    private static final long CHUNK_MS = 5 * 60 * 1000L;

    private final VideoAgentModel agentModel = mock(VideoAgentModel.class);
    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final AgentTelemetry telemetry = mock(AgentTelemetry.class);
    private final VideoChunkingService service = new VideoChunkingService(
            agentModel, embeddingClient, telemetry, 3);

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void limitsConcurrencyAndKeepsOriginalOrder() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        CountDownLatch firstGroup = new CountDownLatch(3);
        when(agentModel.summarizeChunk(anyList())).thenAnswer(invocation -> {
            long startMs = firstSegmentStart(invocation.getArgument(0));
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            try {
                firstGroup.countDown();
                if (startMs < 3 * CHUNK_MS) {
                    assertThat(firstGroup.await(2, TimeUnit.SECONDS)).isTrue();
                }
                Thread.sleep(startMs == 0 ? 30 : 5);
                return new VideoChunk.ChunkSummary("summary-" + startMs, List.of("key-" + startMs));
            } finally {
                active.decrementAndGet();
            }
        });

        List<VideoChunk> chunks = service.build(segments(10));

        assertThat(maximum).hasValue(3);
        assertThat(chunks).extracting(VideoChunk::startMs).containsExactlyElementsOf(
                LongStream.range(0, 10).map(index -> index * CHUNK_MS).boxed().toList());
        assertThat(chunks).extracting(VideoChunk::segmentSummary).containsExactlyElementsOf(
                LongStream.range(0, 10).map(index -> index * CHUNK_MS)
                        .mapToObj(startMs -> "summary-" + startMs).toList());
    }

    @Test
    void configuredConcurrencyOneRunsSequentially() {
        VideoChunkingService sequentialService = new VideoChunkingService(
                agentModel, embeddingClient, telemetry, 1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        when(agentModel.summarizeChunk(anyList())).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            try {
                Thread.sleep(10);
                return new VideoChunk.ChunkSummary("summary", List.of());
            } finally {
                active.decrementAndGet();
            }
        });

        sequentialService.build(segments(2));

        assertThat(maximum).hasValue(1);
    }

    @Test
    void propagatesTraceAndOriginalDeadlineAcrossGroups() throws Exception {
        AgentTelemetry realTelemetry = new AgentTelemetry(
                mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS),
                new ObjectMapper(),
                new FolioMetrics(new SimpleMeterRegistry()));
        VideoChunkingService tracedService = new VideoChunkingService(
                agentModel, embeddingClient, realTelemetry, 3);
        Map<Long, String> traces = new ConcurrentHashMap<>();
        Map<Long, Long> remainingTimes = new ConcurrentHashMap<>();
        CountDownLatch firstGroupStarted = new CountDownLatch(3);
        CountDownLatch releaseFirstGroup = new CountDownLatch(1);
        when(agentModel.summarizeChunk(anyList())).thenAnswer(invocation -> {
            long startMs = firstSegmentStart(invocation.getArgument(0));
            traces.put(startMs, realTelemetry.currentTraceId());
            remainingTimes.put(startMs, AgentExecutionBudget.remainingMillis());
            if (startMs < 3 * CHUNK_MS) {
                firstGroupStarted.countDown();
                assertThat(releaseFirstGroup.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return new VideoChunk.ChunkSummary("summary", List.of());
        });

        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<List<VideoChunk>> result = caller.submit(() -> {
                realTelemetry.bind("trace-test");
                try (AgentExecutionBudget.Scope ignored = AgentExecutionBudget.open(1000)) {
                    return tracedService.build(segments(4));
                } finally {
                    realTelemetry.clear();
                }
            });
            assertThat(firstGroupStarted.await(2, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(80);
            releaseFirstGroup.countDown();
            result.get(2, TimeUnit.SECONDS);
        } finally {
            releaseFirstGroup.countDown();
            caller.close();
        }

        assertThat(traces).hasSize(4).allSatisfy((startMs, traceId) ->
                assertThat(traceId).isEqualTo("trace-test"));
        assertThat(remainingTimes.values()).allSatisfy(remaining ->
                assertThat(remaining).isPositive().isLessThanOrEqualTo(1000));
        assertThat(remainingTimes.get(3 * CHUNK_MS))
                .isLessThan(remainingTimes.get(0L) - 40);
    }

    @Test
    void deadlineExceededIsNotConvertedToSummaryFallback() {
        when(agentModel.summarizeChunk(anyList())).thenThrow(
                new AgentExecutionBudget.DeadlineExceededException("expired"));

        assertThatThrownBy(() -> service.build(segments(1)))
                .isInstanceOf(AgentExecutionBudget.DeadlineExceededException.class)
                .hasMessage("expired");
        verify(telemetry, never()).incrementCurrent("summaryFallbacks", 1);
    }

    @Test
    void interruptionIsPropagatedAndRestored() {
        CountDownLatch neverReleased = new CountDownLatch(1);
        when(agentModel.summarizeChunk(anyList())).thenAnswer(invocation -> {
            neverReleased.await();
            return new VideoChunk.ChunkSummary("summary", List.of());
        });
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> service.build(segments(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    private List<VideoContext.VideoSegment> segments(int count) {
        List<VideoContext.VideoSegment> segments = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            VideoContext.VideoSegment segment = mock(VideoContext.VideoSegment.class);
            when(segment.startMs()).thenReturn(index * CHUNK_MS);
            segments.add(segment);
        }
        return segments;
    }

    private long firstSegmentStart(List<VideoContext.VideoSegment> segments) {
        return segments.get(0).startMs();
    }
}
