package com.folio.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.service.AgentTelemetry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VideoAgentModelTest {

    private static final AgentState.AgentPlan PLAN = new AgentState.AgentPlan(
            "提炼核心知识", List.of("提炼核心知识并附自测答案"));
    private static final AgentState.CriticResult NO_CRITIQUE = new AgentState.CriticResult(
            false, List.of(), List.of(), List.of(), List.of());
    private static final String LEARNING_INSTRUCTION =
            "学习模式：key=outline 知识点大纲、key=quiz 自测题(每题附答案)、key=pitfalls 易错点。";
    private static final String FULL_LEARNING_INSTRUCTION =
            "在结论之外,额外产出以下产物段落:key=outline 知识点大纲、key=keypoints 重点难点、"
                    + "key=quiz 自测题(每题附答案)、key=pitfalls 易错点。";

    @Mock
    private LlmGateway gateway;
    @Mock
    private AgentTelemetry telemetry;

    private VideoAgentModel model;

    @BeforeEach
    void setUp() {
        model = new VideoAgentModel(gateway, new ObjectMapper(), telemetry);
    }

    @Test
    void executeRestoresEvidenceFromCatalogAndPreservesSections() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(validDraft("[1, 2]"));

        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE, LEARNING_INSTRUCTION);

        assertEquals(List.of("梯度下降用于最小化损失函数"), result.conclusions());
        assertEquals(2, result.evidence().size());
        assertEvidence(result.evidence().get(0), 120_000, "ASR", "梯度下降通过迭代更新参数来最小化损失函数。");
        assertEvidence(result.evidence().get(1), 120_000, "OCR", "Gradient descent: minimize loss");
        assertEquals("quiz", result.sections().get(0).key());
        assertEquals("梯度下降用于最小化损失函数", result.evidence().get(0).claim());

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("EXECUTOR"), prompt.capture());
        assertTrue(prompt.getValue().contains("evidenceIds"));
        assertTrue(prompt.getValue().contains("3 到 5 条"));
        assertTrue(prompt.getValue().contains("每题必须附答案"));
        assertFalse(prompt.getValue().contains("evidenceFrames"));
        assertFalse(prompt.getValue().contains("https://internal.example/frame.jpg"));
        assertFalse(prompt.getValue().contains("s3://internal/course.mp4"));
    }

    @Test
    void executeRetriesInvalidBindingsOnlyOnce() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(validDraft("[99]"), validDraft("[2]"));
        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE);
        assertEquals("OCR", result.evidence().getFirst().source());
        verify(gateway, times(2)).chat(eq("EXECUTOR"), anyString());
        verify(telemetry).incrementCurrent("structuredOutputRetries", 1);
    }

    @Test
    void executeRejectsEmptyDraftAfterRetry() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn("{}");
        assertThrows(IllegalStateException.class, () -> model.execute(context(), PLAN, NO_CRITIQUE));
        verify(gateway, times(2)).chat(eq("EXECUTOR"), anyString());
    }

    @Test
    void executeRejectsOutOfRangeEvidenceId() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(validDraft("[99]"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> model.execute(context(), PLAN, NO_CRITIQUE));

        assertTrue(rootCause(error).getMessage().contains("证据 ID 越界"));
    }

    @Test
    void executeRejectsEmptyEvidenceIds() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(validDraft("[]"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> model.execute(context(), PLAN, NO_CRITIQUE));

        assertTrue(rootCause(error).getMessage().contains("不能为空"));
    }

    @Test
    void executeRejectsConclusionWithoutBinding() {
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn("""
                {
                  "title": "学习笔记",
                  "conclusions": ["有证据的结论", "没有绑定的结论"],
                  "evidence": [{"claim": "有证据的结论", "evidenceIds": [1]}],
                  "suggestions": []
                }
                """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> model.execute(context(), PLAN, NO_CRITIQUE));

        assertTrue(rootCause(error).getMessage().contains("每条结论"));
    }

    @Test
    void executeRetriesMalformedJsonOnce() {
        when(gateway.chat(eq("EXECUTOR"), anyString()))
                .thenReturn("不是 JSON", validDraft("[1]"));

        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE);

        assertEquals(1, result.evidence().size());
        verify(gateway, times(2)).chat(eq("EXECUTOR"), anyString());
        verify(telemetry).incrementCurrent("structuredOutputRetries", 1);
    }

    @Test
    void chunkSummaryUsesStructuredRetryAndCompactCatalog() {
        when(gateway.chat(eq("CHUNK_SUMMARY"), anyString()))
                .thenReturn("{broken", "{\"segmentSummary\":\"梯度下降\",\"keywords\":[\"优化\"]}");

        VideoChunk.ChunkSummary summary = model.summarizeChunk(context().segments());

        assertEquals("梯度下降", summary.segmentSummary());
        assertEquals(List.of("优化"), summary.keywords());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).chat(eq("CHUNK_SUMMARY"), prompt.capture());
        assertTrue(prompt.getAllValues().get(0).contains("字段类型必须严格匹配"));
        assertFalse(prompt.getAllValues().get(0).contains("evidenceFrames"));
        verify(telemetry).incrementCurrent("structuredOutputRetries", 1);
    }

    @Test
    void plannerAndCriticUseCompactCatalogWithoutInventedRequirements() {
        when(gateway.chat(eq("PLANNER"), anyString()))
                .thenReturn("{\"understoodGoal\":\"学习课程\",\"tasks\":[\"提炼核心知识\"]}");
        when(gateway.chat(eq("CRITIC"), anyString()))
                .thenReturn("{\"passed\":true,\"feedback\":[],\"missingRequirements\":[],"
                        + "\"unsupportedClaims\":[],\"requiredTimestamps\":[]}");
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(validDraft("[1]"));

        model.plan(context(), LEARNING_INSTRUCTION);
        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE);
        model.critique(context(), PLAN, result, LEARNING_INSTRUCTION);

        ArgumentCaptor<String> plannerPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> criticPrompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("PLANNER"), plannerPrompt.capture());
        verify(gateway).chat(eq("CRITIC"), criticPrompt.capture());
        assertTrue(plannerPrompt.getValue().contains("不得自行增加行业、例题、题型、数量、类别或格式要求"));
        assertTrue(criticPrompt.getValue().contains("证据原文的语义是否真正支持"));
        assertTrue(criticPrompt.getValue().contains("timestampMs 是否等于目录项 startMs"));
        assertTrue(criticPrompt.getValue().contains("不得新增未约定的行业、例题、题型、数量"));
        assertFalse(plannerPrompt.getValue().contains("s3://internal/course.mp4"));
        assertFalse(criticPrompt.getValue().contains("https://internal.example/frame.jpg"));
    }

    @Test
    void learningUsesOneOriginalSentenceAndRetriesUnknownIds() {
        when(gateway.chat(eq("LEARNING_SELECTION"), anyString())).thenReturn("{\"sentenceIds\":[1]}");
        String draft = """
                {"title":"梯度下降","concepts":[{"sentenceId":1,"topic":"梯度下降优化",
                 "question":"梯度下降如何最小化损失函数？","answer":"梯度下降通过迭代更新参数来最小化损失函数。","misreading":"梯度下降无需迭代更新参数。"}],
                 "suggestions":["重看迭代过程"]}
                """;
        when(gateway.chat(eq("EXECUTOR"), anyString()))
                .thenReturn(draft.replace(":1,", ":999,"), draft);

        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE, FULL_LEARNING_INSTRUCTION);
        assertEquals(List.of("梯度下降通过迭代更新参数来最小化损失函数。"), result.conclusions());
        assertEquals(1, result.evidence().size());
        assertEquals(List.of("问：梯度下降如何最小化损失函数？ 答：梯度下降通过迭代更新参数来最小化损失函数。 [02:00]"),
                result.sections().get(2).items());
        assertEquals("误读：“梯度下降无需迭代更新参数。”　纠正：梯度下降通过迭代更新参数来最小化损失函数。 [02:00]",
                result.sections().get(3).items().getFirst());
        verify(gateway, times(2)).chat(eq("EXECUTOR"), anyString());
        verify(telemetry).incrementCurrent("structuredOutputRetries", 1);
    }

    @Test
    void filteredSentenceIdsRemainContiguousAndResolveOriginalTimestamps() {
        var segments = java.util.stream.IntStream.range(0, 11)
                .mapToObj(i -> new VideoContext.VideoSegment(i * 15000, (i + 1) * 15000,
                        "所以。第" + i + "步更新的参数会影响下一次的预测结果。", List.of(), List.of())).toList();
        var excerpts = new LearningExcerpts(EvidenceBinder.fromSegments(segments));
        assertEquals(11, excerpts.sentences().size());
        var picked = excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(11)));
        assertEquals("第10步更新的参数会影响下一次的预测结果。", picked.getFirst().text());
        var choice = new LearningExcerpts.Choice(11, "更新", "影响什么？", "影响下一次的预测结果。", "无影响。");
        var result = excerpts.restore(new LearningExcerpts.Selection("课", List.of(choice), List.of()), picked);
        assertEvidence(result.evidence().getFirst(), 150000, "ASR", "所以。第10步更新的参数会影响下一次的预测结果。");
        assertThrows(IllegalArgumentException.class, () -> excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(12))));
    }

    @Test
    void excerptIdSelectsTheRightSentenceWithinTheRightTimeWindow() {
        var segments = List.of(
                new VideoContext.VideoSegment(0, 15000, "过渡。", List.of("Slide"), List.of()),
                new VideoContext.VideoSegment(15000, 30000, "第一句。学习率控制步长。", List.of(), List.of()));
        var excerpts = new LearningExcerpts(EvidenceBinder.fromSegments(segments));
        var choice = new LearningExcerpts.Choice(4, "学习率", "什么控制步长？", "学习率控制步长。", "注意学习率的作用。");
        var picked = excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(4, 4)));
        assertEquals(1, picked.size());
        var selection = new LearningExcerpts.Selection("课", List.of(choice), List.of("复习"));
        assertThrows(IllegalArgumentException.class, () -> excerpts.restore(selection,
                excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(3)))));
        var result = excerpts.restore(selection, picked);
        assertEquals(List.of("学习率控制步长。"), result.conclusions());
        assertEvidence(result.evidence().getFirst(), 15000, "ASR", "第一句。学习率控制步长。");
        assertTrue(result.sections().stream().allMatch(section -> section.items().getFirst().endsWith("[00:15]")));
        assertThrows(IllegalArgumentException.class, () -> excerpts.restore(
                new LearningExcerpts.Selection("课", List.of(choice, choice), List.of("复习")), picked));
    }

    @Test
    void mismatchedVerbatimStudySourceFailsEvenBeforeModelReview() {
        var forged = new AnalysisResult("标题", List.of("学习率"), List.of(
                new AnalysisResult.Evidence(120000, "ASR", "并不存在的引文", "学习率")),
                List.of(), List.of(new AnalysisResult.Section("quiz", "题", List.of("问答"))));
        var verdict = model.critique(context(), PLAN, forged, "检查题目与答案");
        assertFalse(verdict.passed());
        assertEquals(List.of(120000L), verdict.requiredTimestamps());
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    private static VideoContext context() {
        return new VideoContext(
                "s3://internal/course.mp4",
                "学习 CS231N 课程，提炼核心知识、易错点并生成带答案的自测题",
                List.of(new VideoContext.VideoSegment(
                        120_000,
                        180_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。",
                        List.of("Gradient descent: minimize loss"),
                        List.of("https://internal.example/frame.jpg"))));
    }

    private static String validDraft(String evidenceIds) {
        return """
                {
                  "title": "学习笔记",
                  "conclusions": ["梯度下降用于最小化损失函数"],
                  "evidence": [
                    {"claim": "梯度下降用于最小化损失函数", "evidenceIds": %s}
                  ],
                  "suggestions": ["结合公式复习"],
                  "sections": [
                    {"key": "quiz", "title": "自测题", "items": ["问：梯度下降的目标是什么？答：最小化损失函数。"]}
                  ]
                }
                """.formatted(evidenceIds);
    }

    private static void assertEvidence(AnalysisResult.Evidence evidence,
                                       long timestampMs,
                                       String source,
                                       String content) {
        assertEquals(timestampMs, evidence.timestampMs());
        assertEquals(source, evidence.source());
        assertEquals(content, evidence.content());
    }

    private static Throwable rootCause(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause;
    }
}
