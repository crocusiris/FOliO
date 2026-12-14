package com.folio.service;

import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceVerificationServiceTest {

    private final EvidenceVerificationService service = new EvidenceVerificationService();
    private final VideoContext context = new VideoContext(
            "lesson.mp4",
            "总结课程",
            List.of(new VideoContext.VideoSegment(
                    120_000,
                    180_000,
                    "接下来讲解二叉树的前序遍历。先访问根节点，再访问左子树和右子树。",
                    List.of("前序遍历：根节点、左子树、右子树"),
                    List.of("frame_000125.jpg"))));

    /** 包含“前序”的文本映射到同一方向，模拟语义相近的两段话。 */
    private final Function<String, List<Double>> topicEmbedder =
            text -> text.contains("前序") ? List.of(1.0, 0.0) : List.of(0.0, 1.0);

    @Test
    void acceptsVerbatimEvidenceAtTheDeclaredTimestamp() {
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "根节点、左子树、右子树", "前序遍历顺序");

        assertThat(service.verify(context, evidence).method()).isEqualTo(EvidenceVerificationService.Method.EXACT);
        assertTrue(service.supportsClaim(context, "前序遍历顺序", evidence));
    }

    @Test
    void rejectsTextThatOnlyLooksSimilarToTheSource() {
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "根节点左子树不存在，因此应跳过", "前序遍历顺序");

        assertFalse(service.supported(context, evidence));
    }

    @Test
    void toleratesAsrTyposThroughBigramCoverage() {
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                130_000, "ASR", "接下来讲解二叉数的前序遍历", "课程讲解前序遍历");

        EvidenceVerificationService.Verdict verdict = service.verify(context, evidence);

        assertThat(verdict.method()).isEqualTo(EvidenceVerificationService.Method.LEXICAL);
        assertThat(verdict.score()).isGreaterThanOrEqualTo(0.6);
    }

    @Test
    void rejectsUnrelatedTextAndWrongTimestamps() {
        assertFalse(service.supported(context, new AnalysisResult.Evidence(
                130_000, "ASR", "今天天气很好适合出门", "无关")));
        assertFalse(service.supported(context, new AnalysisResult.Evidence(
                10_000, "ASR", "接下来讲解二叉树的前序遍历", "时间戳不在片段内")));
    }

    @Test
    void acceptsParaphraseThroughEmbeddingAndCountsTheVerdict() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        EvidenceVerificationService semantic = new EvidenceVerificationService(
                topicEmbedder, new FolioMetrics(registry), 0.6, 0.82, 0.25, 0.8);
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "前序遍历先看根再看左右孩子", "前序遍历顺序");

        assertThat(service.supported(context, evidence)).isFalse();
        assertThat(semantic.verify(context, evidence).method()).isEqualTo(EvidenceVerificationService.Method.SEMANTIC);
        assertThat(registry.get("folio.evidence.verdicts").tag("method", "SEMANTIC").counter().count()).isEqualTo(1);
    }

    @Test
    void semanticCheckRefusesEvidenceThatIntroducesNegation() {
        EvidenceVerificationService semantic = new EvidenceVerificationService(
                topicEmbedder, null, 0.6, 0.82, 0.25, 0.8);
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "前序遍历不先看根节点", "前序遍历顺序");

        assertFalse(semantic.supported(context, evidence));
    }

    @Test
    void embeddingFailureFallsBackToLexicalVerdict() {
        EvidenceVerificationService failing = new EvidenceVerificationService(
                text -> { throw new IllegalStateException("embedding down"); }, null, 0.6, 0.82, 0.25, 0.8);
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "前序遍历先看根再看左右孩子", "前序遍历顺序");

        assertFalse(failing.supported(context, evidence));
    }

    @Test
    void claimBindingToleratesMinorRewording() {
        AnalysisResult.Evidence evidence = new AnalysisResult.Evidence(
                125_000, "OCR", "根节点、左子树、右子树", "前序遍历顺序是根左右");

        assertTrue(service.supportsClaim(context, "前序遍历的顺序是根左右", evidence));
        assertFalse(service.supportsClaim(context, "中序遍历可以得到有序序列", evidence));
    }
}
