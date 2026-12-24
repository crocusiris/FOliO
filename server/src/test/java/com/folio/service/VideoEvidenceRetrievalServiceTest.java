package com.folio.service;

import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoRetrievalIntent;
import com.folio.llm.EmbeddingClient;
import com.folio.llm.VideoAgentModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VideoEvidenceRetrievalServiceTest {

    @Test
    void ranksLaterSubstantiveChineseSegmentAboveEarlierGenericOverlapInSameChunk() {
        String query = "这个系统出现故障时应该如何解决缓存雪崩问题";
        VideoEvidenceRetrievalService service = serviceFor(
                new VideoRetrievalIntent(query, List.of("如何解决缓存雪崩问题"), List.of()));

        VideoChunk chunk = new VideoChunk(
                0L,
                300_000L,
                "系统故障与缓存稳定性讨论",
                List.of("系统", "故障"),
                List.of(
                        segment(0L, 10_000L, "今天先介绍这个系统，大家都很关心出现的问题以及如何处理", List.of()),
                        segment(10_000L, 20_000L, "平时这个系统容易出现各种问题，我们看看一般如何定位", List.of()),
                        segment(20_000L, 30_000L, "这部分继续聊这个系统出现问题后通常如何回溯", List.of()),
                        segment(180_000L, 200_000L, "真正触发故障的是缓存雪崩，可以通过随机过期时间来解决", List.of())
                ),
                List.of(1.0, 0.0));

        List<VideoContext.VideoSegment> ranked = service.retrieve(1L, query, List.of(chunk));

        assertEquals(180_000L, ranked.get(0).startMs());
    }

    @Test
    void ignoresSingleChineseCharacterMatchesAndUsesOcrBigrams() {
        String query = "模型收敛为什么变慢";
        VideoEvidenceRetrievalService singleCharService = serviceFor(
                new VideoRetrievalIntent(query, List.of("模型收敛为什么变慢"), List.of()));

        VideoChunk singleCharChunk = new VideoChunk(
                0L,
                120_000L,
                "训练过程",
                List.of(),
                List.of(
                        segment(0L, 10_000L, "今天先讲讲基础概念和背景", List.of()),
                        segment(60_000L, 70_000L, "模版里收了好多东西，变化不快也不慢", List.of())
                ),
                List.of(1.0, 0.0));

        List<VideoContext.VideoSegment> singleCharRanked =
                singleCharService.retrieve(1L, query, List.of(singleCharChunk));
        assertEquals(0L, singleCharRanked.get(0).startMs());

        String ocrQuery = "画面上展示的限流熔断配置";
        VideoEvidenceRetrievalService ocrService = serviceFor(
                new VideoRetrievalIntent(ocrQuery, List.of("限流熔断配置详解"), List.of("限流熔断配置详解")));
        VideoChunk ocrChunk = new VideoChunk(
                0L,
                120_000L,
                "高可用策略",
                List.of(),
                List.of(
                        segment(0L, 10_000L, "先看概览", List.of("画面展示")),
                        segment(10_000L, 20_000L, "继续看结构", List.of("画面展示")),
                        segment(90_000L, 100_000L, "看这一页", List.of("核心策略：限流熔断配置"))
                ),
                List.of(1.0, 0.0));

        List<VideoContext.VideoSegment> ocrRanked = ocrService.retrieve(1L, ocrQuery, List.of(ocrChunk));
        assertEquals(90_000L, ocrRanked.get(0).startMs());
    }

    @Test
    void preservesEnglishKeywordRankingPath() {
        String query = "How does cosine similarity search work in Qdrant";
        VideoEvidenceRetrievalService service = serviceFor(
                new VideoRetrievalIntent(query, List.of("cosine", "qdrant"), List.of("vector index")));

        VideoChunk primaryChunk = new VideoChunk(
                0L,
                300_000L,
                "Vector search overview",
                List.of("qdrant", "cosine"),
                List.of(
                        segment(0L, 10_000L, "Welcome to the intro", List.of()),
                        segment(20_000L, 30_000L, "Qdrant stores embeddings", List.of()),
                        segment(40_000L, 50_000L, "Qdrant computes cosine distance", List.of("Vector Index"))
                ),
                List.of(1.0, 0.0));
        VideoChunk secondaryChunk = new VideoChunk(
                300_000L,
                600_000L,
                "Closing remarks",
                List.of(),
                List.of(segment(300_000L, 310_000L, "Unrelated outro", List.of())),
                List.of(0.0, 1.0));

        List<VideoContext.VideoSegment> ranked =
                service.retrieve(1L, query, List.of(primaryChunk, secondaryChunk));

        assertEquals(
                List.of(40_000L, 20_000L, 0L, 300_000L),
                ranked.stream().map(VideoContext.VideoSegment::startMs).toList());
    }

    private VideoEvidenceRetrievalService serviceFor(VideoRetrievalIntent intent) {
        VideoAgentModel agentModel = new VideoAgentModel(null, null, null) {
            @Override
            public VideoRetrievalIntent planRetrieval(String goal) {
                return intent;
            }
        };
        EmbeddingClient embeddingClient = new EmbeddingClient("", "", "", null) {
            @Override
            public List<Double> embed(String text) {
                return List.of(1.0, 0.0);
            }
        };
        QdrantVectorStore vectorStore =
                new QdrantVectorStore(false, "http://localhost:6333", "", "test_chunks", null);
        AgentTelemetry telemetry = new AgentTelemetry(null, null, null);
        return new VideoEvidenceRetrievalService(agentModel, embeddingClient, vectorStore, telemetry);
    }

    private VideoContext.VideoSegment segment(long startMs, long endMs, String transcript, List<String> ocrTexts) {
        return new VideoContext.VideoSegment(startMs, endMs, transcript, ocrTexts, List.of());
    }
}
