package com.folio.service;

import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoEvidenceHit;
import com.folio.dto.VideoRetrievalIntent;
import com.folio.llm.VideoAgentModel;
import com.folio.llm.EmbeddingClient;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 查询感知的视频证据检索：语义召回负责“说了什么”，OCR 通道负责“画面写了什么”。 */
@Service
public class VideoEvidenceRetrievalService {

    private static final int TOP_K = 3;
    private static final int MAX_USER_HITS = 8;
    private static final int MAX_SNIPPET_LENGTH = 180;

    private final VideoAgentModel agentModel;
    private final EmbeddingClient embeddingClient;
    private final QdrantVectorStore vectorStore;
    private final AgentTelemetry telemetry;

    public VideoEvidenceRetrievalService(VideoAgentModel agentModel,
                                         EmbeddingClient embeddingClient,
                                         QdrantVectorStore vectorStore,
                                         AgentTelemetry telemetry) {
        this.agentModel = agentModel;
        this.embeddingClient = embeddingClient;
        this.vectorStore = vectorStore;
        this.telemetry = telemetry;
    }

    public List<VideoContext.VideoSegment> retrieve(Long mediaId,
                                                     String goal,
                                                     List<VideoChunk> chunks) {
        return rank(mediaId, goal, chunks).stream()
                .map(ScoredSegment::segment)
                .toList();
    }

    public List<VideoEvidenceHit> search(Long mediaId,
                                         String query,
                                         List<VideoChunk> chunks) {
        return rank(mediaId, query, chunks).stream()
                .limit(MAX_USER_HITS)
                .map(this::toHit)
                .toList();
    }

    private List<ScoredSegment> rank(Long mediaId,
                                     String goal,
                                     List<VideoChunk> chunks) {
        VideoRetrievalIntent intent = retrievalIntent(goal);
        List<Double> queryEmbedding = embed(intent.semanticQuery());
        Map<String, Double> vectorScores = vectorScores(mediaId, queryEmbedding);

        List<ScoredChunk> rankedChunks = chunks.stream()
                .map(chunk -> new ScoredChunk(
                        chunk, score(intent, queryEmbedding, vectorScores, chunk)))
                .sorted(Comparator.comparingDouble(ScoredChunk::score).reversed())
                .limit(TOP_K)
                .toList();
        if (!rankedChunks.isEmpty()) {
            telemetry.valueCurrent("retrievalTopScore",
                    rankedChunks.get(0).score());
            telemetry.incrementCurrent("retrievalChunks", rankedChunks.size());
        }
        Map<String, Double> queryBigramWeights = queryBigramWeights(goal, rankedChunks);
        return rankedChunks.stream()
                .flatMap(chunk -> chunk.chunk().rawSegments().stream()
                        .map(segment -> scoreSegment(intent, chunk.score(), segment, queryBigramWeights)))
                .sorted(Comparator.comparingDouble(ScoredSegment::score).reversed()
                        .thenComparingLong(result -> result.segment().startMs()))
                .toList();
    }

    public void index(Long mediaId, List<VideoChunk> chunks) {
        try {
            vectorStore.upsert(mediaId, chunks);
            telemetry.incrementCurrent("vectorStoreWrites", chunks.size());
        } catch (RuntimeException e) {
            // 向量库挂了仍可走内存向量和关键词，别让检索基础设施拖垮分析主链路。
            telemetry.incrementCurrent("vectorStoreFallbacks", 1);
        }
    }

    private double score(VideoRetrievalIntent intent,
                         List<Double> queryEmbedding,
                         Map<String, Double> vectorScores,
                         VideoChunk chunk) {
        Double remoteScore = vectorScores.get(chunkKey(chunk));
        double semanticScore = remoteScore == null
                ? cosine(queryEmbedding, chunk.embedding())
                : remoteScore;
        return semanticScore * 0.6
                + termScore(intent.keywords(), searchableText(chunk)) * 0.25
                + termScore(intent.visualKeywords(), visualText(chunk)) * 0.15;
    }

    private Map<String, Double> vectorScores(Long mediaId, List<Double> queryEmbedding) {
        Map<String, Double> scores = new LinkedHashMap<>();
        if (mediaId == null || queryEmbedding.isEmpty()) return scores;
        try {
            vectorStore.search(mediaId, queryEmbedding, TOP_K * 2).forEach(hit ->
                    scores.put(hit.startMs() + ":" + hit.endMs(), hit.score()));
        } catch (RuntimeException e) {
            telemetry.incrementCurrent("vectorStoreFallbacks", 1);
        }
        return scores;
    }

    private ScoredSegment scoreSegment(VideoRetrievalIntent intent,
                                       double chunkScore,
                                       VideoContext.VideoSegment segment,
                                       Map<String, Double> queryBigramWeights) {
        String ocrText = String.join(" ", normalizedOcrTexts(segment));
        double transcriptScore = termScore(intent.keywords(), segment.transcript())
                + chineseBigramScore(queryBigramWeights, segment.transcript()) * 0.5;
        double visualScore = termScore(intent.visualKeywords(), ocrText)
                + chineseBigramScore(queryBigramWeights, ocrText) * 0.5;
        return new ScoredSegment(
                segment,
                chunkScore * 0.55 + transcriptScore * 0.25 + visualScore * 0.20,
                transcriptScore,
                visualScore);
    }

    private VideoEvidenceHit toHit(ScoredSegment result) {
        VideoContext.VideoSegment segment = result.segment();
        List<String> ocrTexts = normalizedOcrTexts(segment);
        boolean hasTranscript = !segment.transcript().isBlank();
        boolean hasOcr = !ocrTexts.isEmpty();
        String source = hasTranscript && hasOcr
                ? "ASR+OCR"
                : hasOcr ? "OCR" : hasTranscript ? "ASR" : "时间片段";
        String ocrText = String.join(" ", ocrTexts);
        String preferred = result.visualScore() > result.transcriptScore() ? ocrText : segment.transcript();
        if (preferred.isBlank()) preferred = hasOcr ? ocrText : segment.transcript();
        if (preferred.isBlank()) preferred = "该时间段暂无可展示文本";
        return new VideoEvidenceHit(
                segment.startMs(),
                segment.endMs(),
                source,
                abbreviate(preferred),
                segment.transcript(),
                ocrTexts);
    }

    private String searchableText(VideoChunk chunk) {
        return String.join(" ",
                chunk.segmentSummary(),
                String.join(" ", chunk.keywords()),
                chunk.rawSegments().stream()
                        .map(VideoContext.VideoSegment::transcript)
                        .collect(java.util.stream.Collectors.joining(" ")));
    }

    private String visualText(VideoChunk chunk) {
        return chunk.rawSegments().stream()
                .flatMap(segment -> normalizedOcrTexts(segment).stream())
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private List<String> normalizedOcrTexts(VideoContext.VideoSegment segment) {
        return segment.ocrTexts().stream()
                .filter(java.util.Objects::nonNull)
                .map(String::trim)
                .filter(text -> !text.isBlank())
                .distinct()
                .toList();
    }

    private double termScore(List<String> terms, String content) {
        String normalizedContent = normalize(content);
        List<String> normalizedTerms = terms.stream()
                .map(this::normalize)
                .filter(term -> !term.isBlank())
                .distinct()
                .toList();
        long matched = normalizedTerms.stream().filter(normalizedContent::contains).count();
        return normalizedTerms.isEmpty() ? 0 : (double) matched / normalizedTerms.size();
    }

    private Map<String, Double> queryBigramWeights(String query, List<ScoredChunk> rankedChunks) {
        Set<String> queryBigrams = chineseBigrams(query);
        if (queryBigrams.isEmpty()) return Map.of();
        List<VideoContext.VideoSegment> segments = rankedChunks.stream()
                .flatMap(chunk -> chunk.chunk().rawSegments().stream())
                .toList();
        if (segments.isEmpty()) return Map.of();

        Map<String, Integer> docFreq = new LinkedHashMap<>();
        for (VideoContext.VideoSegment segment : segments) {
            Set<String> segmentBigrams = new LinkedHashSet<>(chineseBigrams(segment.transcript()));
            segmentBigrams.addAll(chineseBigrams(String.join(" ", normalizedOcrTexts(segment))));
            for (String bigram : queryBigrams) {
                if (segmentBigrams.contains(bigram)) {
                    docFreq.merge(bigram, 1, Integer::sum);
                }
            }
        }
        int totalSegments = segments.size();
        Map<String, Double> weights = new LinkedHashMap<>();
        for (String bigram : queryBigrams) {
            int df = docFreq.getOrDefault(bigram, 0);
            weights.put(bigram, Math.log((totalSegments + 1.0) / Math.max(1, df)));
        }
        return weights;
    }

    private double chineseBigramScore(Map<String, Double> bigramWeights, String content) {
        if (bigramWeights.isEmpty()) return 0;
        Set<String> contentBigrams = chineseBigrams(content);
        if (contentBigrams.isEmpty()) return 0;
        double matchedWeight = 0;
        double totalWeight = 0;
        for (Map.Entry<String, Double> entry : bigramWeights.entrySet()) {
            double weight = entry.getValue();
            totalWeight += weight;
            if (contentBigrams.contains(entry.getKey())) {
                matchedWeight += weight;
            }
        }
        return totalWeight == 0 ? 0 : matchedWeight / totalWeight;
    }

    private Set<String> chineseBigrams(String text) {
        if (text == null || text.isBlank()) return Set.of();
        int[] codePoints = text.codePoints().toArray();
        Set<String> bigrams = new LinkedHashSet<>();
        for (int i = 0; i + 1 < codePoints.length; i++) {
            if (isHan(codePoints[i]) && isHan(codePoints[i + 1])) {
                bigrams.add(new String(codePoints, i, 2));
            }
        }
        return bigrams;
    }

    private boolean isHan(int codePoint) {
        return Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN;
    }

    private double cosine(List<Double> left, List<Double> right) {
        if (left.size() != right.size() || left.isEmpty()) return 0;
        double dot = 0;
        double leftLength = 0;
        double rightLength = 0;
        for (int i = 0; i < left.size(); i++) {
            dot += left.get(i) * right.get(i);
            leftLength += left.get(i) * left.get(i);
            rightLength += right.get(i) * right.get(i);
        }
        if (leftLength == 0 || rightLength == 0) return 0;
        return dot / (Math.sqrt(leftLength) * Math.sqrt(rightLength));
    }

    private VideoRetrievalIntent retrievalIntent(String goal) {
        try {
            VideoRetrievalIntent intent = agentModel.planRetrieval(goal);
            if (!intent.semanticQuery().isBlank()) return intent;
        } catch (RuntimeException e) {
            telemetry.incrementCurrent("retrievalIntentFallbacks", 1);
        }
        return new VideoRetrievalIntent(goal, fallbackTerms(goal), fallbackTerms(goal));
    }

    private List<Double> embed(String text) {
        try {
            return embeddingClient.embed(text);
        } catch (RuntimeException e) {
            telemetry.incrementCurrent("embeddingFallbacks", 1);
            return List.of();
        }
    }

    private String chunkKey(VideoChunk chunk) {
        return chunk.startTime() + ":" + chunk.endTime();
    }

    private List<String> fallbackTerms(String query) {
        if (query == null || query.isBlank()) return List.of();
        List<String> terms = java.util.Arrays.stream(query.trim().split("[\\s，。！？、,.;:：；!?]+"))
                .map(String::trim)
                .filter(term -> term.length() >= 2)
                .distinct()
                .limit(8)
                .toList();
        return terms.isEmpty() ? List.of(query.trim()) : terms;
    }

    private String normalize(String value) {
        return value == null ? "" : value.toLowerCase().replaceAll("\\s+", "");
    }

    private String abbreviate(String value) {
        String normalized = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return normalized.length() <= MAX_SNIPPET_LENGTH
                ? normalized
                : normalized.substring(0, MAX_SNIPPET_LENGTH) + "...";
    }

    private record ScoredChunk(VideoChunk chunk, double score) {
    }

    private record ScoredSegment(
            VideoContext.VideoSegment segment,
            double score,
            double transcriptScore,
            double visualScore
    ) {
    }
}
