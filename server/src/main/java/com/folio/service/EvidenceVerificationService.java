package com.folio.service;

import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import com.folio.llm.EmbeddingClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 校验 Executor 给出的证据能否在原始 ASR/OCR 中找到。
 *
 * <p>三级判定，越往后越宽松、越贵：
 * <ol>
 *   <li>EXACT：规范化后证据原文是片段文本的子串；</li>
 *   <li>LEXICAL：证据的字符二元组有足够比例出现在某个句子窗口里，容忍 ASR 错字和轻微改写；</li>
 *   <li>SEMANTIC：Embedding 余弦相似度达标，同时要求一定的字面重合、且证据没有引入原文没有的否定词，
 *       防止“看起来相似但意思相反”的证据蒙混过关。</li>
 * </ol>
 * Embedding 不可用时语义判定直接跳过，不影响主链路。
 */
@Service
public class EvidenceVerificationService {

    public enum Method { EXACT, LEXICAL, SEMANTIC, UNSUPPORTED }

    public record Verdict(Method method, double score) {
        public boolean supported() {
            return method != Method.UNSUPPORTED;
        }

        static Verdict unsupported(double score) {
            return new Verdict(Method.UNSUPPORTED, score);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(EvidenceVerificationService.class);
    private static final Pattern SENTENCE_BREAK = Pattern.compile("[。！？!?；;\\n]+");
    private static final Pattern NEGATION = Pattern.compile("不|没|无|非|未|别|否|\\bnot\\b|\\bno\\b|n't");
    private static final int MAX_WINDOW_SENTENCES = 3;
    private static final int SEMANTIC_CANDIDATES = 3;
    private static final int EMBEDDING_CACHE_SIZE = 512;

    private final Function<String, List<Double>> embedder;
    private final FolioMetrics metrics;
    private final double lexicalThreshold;
    private final double semanticThreshold;
    private final double semanticMinLexical;
    private final double claimThreshold;
    private final Map<String, List<Double>> embeddingCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Double>> eldest) {
            return size() > EMBEDDING_CACHE_SIZE;
        }
    };

    /** 纯词面校验，不依赖外部服务；用于单元测试和离线评测。 */
    public EvidenceVerificationService() {
        this(null, null, 0.6, 0.82, 0.25, 0.8);
    }

    @Autowired
    public EvidenceVerificationService(ObjectProvider<EmbeddingClient> embeddingClient,
                                       ObjectProvider<FolioMetrics> metrics,
                                       @Value("${agent.evidence.semantic-enabled:true}") boolean semanticEnabled,
                                       @Value("${agent.evidence.lexical-threshold:0.6}") double lexicalThreshold,
                                       @Value("${agent.evidence.semantic-threshold:0.82}") double semanticThreshold,
                                       @Value("${agent.evidence.semantic-min-lexical:0.25}") double semanticMinLexical,
                                       @Value("${agent.evidence.claim-threshold:0.8}") double claimThreshold) {
        this(semanticEnabled && embeddingClient.getIfAvailable() != null
                        ? embeddingClient.getIfAvailable()::embed : null,
                metrics.getIfAvailable(),
                lexicalThreshold, semanticThreshold, semanticMinLexical, claimThreshold);
    }

    EvidenceVerificationService(Function<String, List<Double>> embedder,
                                FolioMetrics metrics,
                                double lexicalThreshold,
                                double semanticThreshold,
                                double semanticMinLexical,
                                double claimThreshold) {
        this.embedder = embedder;
        this.metrics = metrics;
        this.lexicalThreshold = lexicalThreshold;
        this.semanticThreshold = semanticThreshold;
        this.semanticMinLexical = semanticMinLexical;
        this.claimThreshold = claimThreshold;
    }

    public boolean timestampCovered(VideoContext context, AnalysisResult.Evidence evidence) {
        return context != null && evidence != null && context.segments().stream()
                .anyMatch(segment -> containsTimestamp(segment, evidence.timestampMs()));
    }

    public boolean supported(VideoContext context, AnalysisResult.Evidence evidence) {
        return judge(context, evidence).supported();
    }

    /** 与 {@link #supported} 相同的判定，但会把判定方式计入指标；Agent 主循环用它。 */
    public Verdict verify(VideoContext context, AnalysisResult.Evidence evidence) {
        Verdict verdict = judge(context, evidence);
        if (metrics != null) metrics.evidenceVerdict(verdict.method().name());
        return verdict;
    }

    /**
     * 结论与证据的绑定：Executor 被要求原样复制结论，但模型常有细微改写（标点、虚词），
     * 因此允许二元组相似度达到阈值的近似绑定。
     */
    public boolean supportsClaim(VideoContext context, String claim, AnalysisResult.Evidence evidence) {
        if (evidence == null) return false;
        String normalizedClaim = normalize(claim);
        if (normalizedClaim.isEmpty()) return false;
        String boundClaim = normalize(evidence.claim());
        boolean bound = normalizedClaim.equals(boundClaim)
                || dice(bigrams(normalizedClaim), bigrams(boundClaim)) >= claimThreshold;
        return bound && supported(context, evidence);
    }

    private Verdict judge(VideoContext context, AnalysisResult.Evidence evidence) {
        if (context == null || evidence == null || evidence.content() == null || evidence.content().isBlank()) {
            return Verdict.unsupported(0);
        }
        String source = evidence.source() == null ? "" : evidence.source().toUpperCase(Locale.ROOT);
        if (!source.contains("ASR") && !source.contains("OCR")) return Verdict.unsupported(0);

        String content = normalize(evidence.content());
        if (content.isEmpty()) return Verdict.unsupported(0);
        List<String> candidates = context.segments().stream()
                .filter(segment -> containsTimestamp(segment, evidence.timestampMs()))
                .map(segment -> sourceText(segment, source))
                .toList();
        if (candidates.isEmpty()) return Verdict.unsupported(0);

        for (String candidate : candidates) {
            String normalizedCandidate = normalize(candidate);
            if (!normalizedCandidate.isEmpty() && normalizedCandidate.contains(content)) {
                return new Verdict(Method.EXACT, 1);
            }
        }

        Set<String> evidenceGrams = bigrams(content);
        List<ScoredWindow> windows = new ArrayList<>();
        for (String candidate : candidates) {
            for (String window : windows(candidate)) {
                windows.add(new ScoredWindow(window, coverage(evidenceGrams, bigrams(normalize(window)))));
            }
        }
        windows.sort(Comparator.comparingDouble(ScoredWindow::coverage).reversed());
        double bestCoverage = windows.isEmpty() ? 0 : windows.get(0).coverage();
        if (bestCoverage >= lexicalThreshold) return new Verdict(Method.LEXICAL, bestCoverage);

        if (embedder == null || bestCoverage < semanticMinLexical) return Verdict.unsupported(bestCoverage);
        try {
            List<Double> evidenceVector = embed(evidence.content());
            double bestSimilarity = 0;
            for (ScoredWindow window : windows.subList(0, Math.min(SEMANTIC_CANDIDATES, windows.size()))) {
                if (introducesNegation(evidence.content(), window.text())) continue;
                bestSimilarity = Math.max(bestSimilarity, cosine(evidenceVector, embed(window.text())));
            }
            return bestSimilarity >= semanticThreshold
                    ? new Verdict(Method.SEMANTIC, bestSimilarity)
                    : Verdict.unsupported(bestCoverage);
        } catch (RuntimeException e) {
            log.warn("evidence_semantic_check_failed timestampMs={}, fallback to lexical verdict", evidence.timestampMs(), e);
            return Verdict.unsupported(bestCoverage);
        }
    }

    private record ScoredWindow(String text, double coverage) { }

    private List<String> windows(String text) {
        List<String> sentences = SENTENCE_BREAK.splitAsStream(text == null ? "" : text)
                .map(String::trim)
                .filter(sentence -> !sentence.isEmpty())
                .toList();
        List<String> windows = new ArrayList<>();
        for (int start = 0; start < sentences.size(); start++) {
            StringBuilder window = new StringBuilder();
            for (int size = 0; size < MAX_WINDOW_SENTENCES && start + size < sentences.size(); size++) {
                if (size > 0) window.append('。');
                window.append(sentences.get(start + size));
                windows.add(window.toString());
            }
        }
        return windows;
    }

    private List<Double> embed(String text) {
        synchronized (embeddingCache) {
            List<Double> cached = embeddingCache.get(text);
            if (cached != null) return cached;
        }
        List<Double> vector = embedder.apply(text);
        if (vector == null || vector.isEmpty()) throw new IllegalStateException("Embedding 为空");
        synchronized (embeddingCache) {
            embeddingCache.put(text, vector);
        }
        return vector;
    }

    private boolean introducesNegation(String evidence, String window) {
        return countNegations(evidence) > countNegations(window);
    }

    private long countNegations(String text) {
        return NEGATION.matcher(text.toLowerCase(Locale.ROOT)).results().count();
    }

    private boolean containsTimestamp(VideoContext.VideoSegment segment, long timestampMs) {
        return timestampMs >= segment.startMs() && timestampMs < segment.endMs();
    }

    private String sourceText(VideoContext.VideoSegment segment, String source) {
        if (source.contains("ASR") && source.contains("OCR")) {
            return segment.transcript() + "\n" + String.join("\n", segment.ocrTexts());
        }
        if (source.contains("ASR")) return segment.transcript();
        return String.join("\n", segment.ocrTexts());
    }

    static Set<String> bigrams(String normalized) {
        Set<String> grams = new HashSet<>();
        if (normalized.length() == 1) grams.add(normalized);
        for (int i = 0; i + 1 < normalized.length(); i++) grams.add(normalized.substring(i, i + 2));
        return grams;
    }

    /** 证据二元组中有多大比例出现在候选窗口里。 */
    private static double coverage(Set<String> evidence, Set<String> window) {
        if (evidence.isEmpty()) return 0;
        long hit = evidence.stream().filter(window::contains).count();
        return (double) hit / evidence.size();
    }

    private static double dice(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) return 0;
        long shared = left.stream().filter(right::contains).count();
        return 2.0 * shared / (left.size() + right.size());
    }

    private static double cosine(List<Double> left, List<Double> right) {
        if (left.size() != right.size() || left.isEmpty()) return 0;
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.size(); i++) {
            dot += left.get(i) * right.get(i);
            leftNorm += left.get(i) * left.get(i);
            rightNorm += right.get(i) * right.get(i);
        }
        return leftNorm == 0 || rightNorm == 0 ? 0 : dot / Math.sqrt(leftNorm * rightNorm);
    }

    private static String normalize(String value) {
        return value == null
                ? ""
                : value.toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }
}
