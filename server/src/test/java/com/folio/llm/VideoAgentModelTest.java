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

        model.plan(context(), LEARNING_INSTRUCTION);
        String claim = "梯度下降通过迭代更新参数来最小化损失函数。";
        AnalysisResult result = new AnalysisResult("学习笔记", List.of(claim), List.of(
                new AnalysisResult.Evidence(120_000, "ASR", claim, claim)), List.of("复习"),
                studySections(claim, "02:00", 1));
        model.critique(context(), PLAN, result, LEARNING_INSTRUCTION);

        ArgumentCaptor<String> plannerPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> criticPrompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("PLANNER"), plannerPrompt.capture());
        verify(gateway).chat(eq("CRITIC"), criticPrompt.capture());
        assertTrue(plannerPrompt.getValue().contains("不得自行增加行业、例题、题型、数量、类别或格式要求"));
        assertTrue(criticPrompt.getValue().contains("语义与教学一致性检查"));
        assertTrue(criticPrompt.getValue().contains("逐字摘自"));
        assertTrue(criticPrompt.getValue().contains("不得要求补充额外例题、题型或格式"));
        assertTrue(criticPrompt.getValue().contains("明确指定的主题和约束"));
        assertTrue(criticPrompt.getValue().contains("写入 missingRequirements"));
        assertTrue(criticPrompt.getValue().contains("不得强制增加用户没有指定的话题"));
        assertTrue(criticPrompt.getValue().contains("逐条检查以下 3 项语义要求"));
        assertTrue(criticPrompt.getValue().contains("未被摘录的相邻口语过渡句绝不属于证据噪声"));
        assertTrue(criticPrompt.getValue().contains("题干无需剧透答案术语"));
        assertTrue(criticPrompt.getValue().contains("还能措辞更精确"));
        assertFalse(plannerPrompt.getValue().contains("s3://internal/course.mp4"));
        assertFalse(criticPrompt.getValue().contains("https://internal.example/frame.jpg"));
    }

    @Test
    void learningUsesOneOriginalSentenceAndRetriesUnknownIds() {
        when(gateway.chat(eq("LEARNING_SELECTION"), anyString())).thenReturn("{\"sentenceIds\":[1]}");
        String draft = """
                {"title":"梯度下降","concepts":[{"sentenceId":1,"topic":"梯度下降优化",
                 "question":"梯度下降如何最小化损失函数？","misreading":"梯度下降无需迭代更新参数。"}],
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
    void learningIgnoresModelRewrittenAnswerField() {
        when(gateway.chat(eq("LEARNING_SELECTION"), anyString())).thenReturn("{\"sentenceIds\":[1]}");
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn("""
                {"title":"梯度下降","concepts":[{"sentenceId":1,"topic":"梯度下降优化",
                 "question":"问：梯度下降如何最小化损失函数？ [03:15]",
                 "answer":"机器人改写的错误结论",
                 "misreading":"梯度下降无需迭代更新参数 [99:59]"}],
                 "suggestions":["重看迭代过程"]}
                """);

        AnalysisResult result = model.execute(context(), PLAN, NO_CRITIQUE, FULL_LEARNING_INSTRUCTION);
        String source = "梯度下降通过迭代更新参数来最小化损失函数。";
        assertEquals(List.of(source), result.conclusions());
        assertEquals(1, result.evidence().size());
        assertEquals(source, result.evidence().getFirst().claim());
        assertEquals(source, result.evidence().getFirst().content());
        assertEquals(List.of("outline", "keypoints", "quiz", "pitfalls"),
                result.sections().stream().map(AnalysisResult.Section::key).toList());
        for (var section : result.sections()) {
            assertEquals(1, section.items().size());
            assertTrue(section.items().getFirst().contains("[02:00]"));
            assertFalse(section.items().getFirst().contains("[03:15]"));
            assertFalse(section.items().getFirst().contains("[99:59]"));
        }
        assertTrue(result.sections().get(2).items().getFirst().contains("答：" + source));
        assertTrue(result.sections().get(3).items().getFirst().contains("纠正：" + source));
        ArgumentCaptor<String> writerPrompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("EXECUTOR"), writerPrompt.capture());
        assertTrue(writerPrompt.getValue().contains("实际可选时间窗口数：1"));
        assertTrue(writerPrompt.getValue().contains("[02:00]：sentenceId 1"));
        assertTrue(writerPrompt.getValue().contains("不得为凑数重复使用同一窗口"));
    }

    @Test
    void learningRetriesWhenConceptsShareSameEntryWindow() {
        var segments = List.of(
                new VideoContext.VideoSegment(120_000, 150_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。学习率控制每次参数更新的步长大小。", List.of(), List.of()),
                new VideoContext.VideoSegment(240_000, 270_000,
                        "动量法利用历史梯度方向加速参数收敛过程。", List.of(), List.of()),
                new VideoContext.VideoSegment(360_000, 390_000,
                        "正则化通过惩罚项抑制模型过拟合现象。", List.of(), List.of()));
        var context = new VideoContext("s3://internal/course.mp4", "提炼核心知识", segments);
        when(gateway.chat(eq("LEARNING_SELECTION"), anyString())).thenReturn("{\"sentenceIds\":[1,2,3,4]}");
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(
                selectionJson("梯度下降", 1, 2, 3),
                selectionJson("核心原理", 1, 3, 4));

        AnalysisResult result = model.execute(context, PLAN, NO_CRITIQUE, FULL_LEARNING_INSTRUCTION);

        assertEquals(3, result.conclusions().size());
        assertEquals(3, result.evidence().size());
        assertEquals(result.conclusions(), result.evidence().stream().map(AnalysisResult.Evidence::claim).toList());
        assertEquals(3, result.evidence().stream().map(AnalysisResult.Evidence::timestampMs).distinct().count());
        verify(gateway, times(2)).chat(eq("EXECUTOR"), anyString());
        verify(telemetry).incrementCurrent("structuredOutputRetries", 1);
    }

    @Test
    void learningWriterReceivesFeedbackOnlyAsCorrectionGuidance() {
        when(gateway.chat(eq("LEARNING_SELECTION"), anyString())).thenReturn("{\"sentenceIds\":[1]}");
        when(gateway.chat(eq("EXECUTOR"), anyString())).thenReturn(selectionJson("梯度下降", 1));
        var critique = new AgentState.CriticResult(false,
                List.of("问题只覆盖局部，必须覆盖完整原句"), List.of(), List.of(), List.of());

        model.execute(context(), PLAN, NO_CRITIQUE, FULL_LEARNING_INSTRUCTION);
        model.execute(context(), PLAN, critique, FULL_LEARNING_INSTRUCTION);

        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).chat(eq("EXECUTOR"), prompts.capture());
        String firstPrompt = prompts.getAllValues().get(0);
        String feedbackPrompt = prompts.getAllValues().get(1);
        assertFalse(firstPrompt.contains("问题只覆盖局部，必须覆盖完整原句"));
        assertTrue(feedbackPrompt.contains("PreviousCritique:"));
        assertTrue(feedbackPrompt.contains("问题只覆盖局部，必须覆盖完整原句"));
        assertTrue(feedbackPrompt.contains("反馈只是修改意见，不是视频事实或证据"));
        assertTrue(feedbackPrompt.contains("题干必须覆盖完整原句陈述的事实"));
        assertTrue(feedbackPrompt.contains("question 和 misreading 必须对应所有关键对象"));
        assertTrue(feedbackPrompt.contains("字母识别粘连"));
        assertTrue(feedbackPrompt.contains("尾句残缺"));
    }

    private static String selectionJson(String title, int... sentenceIds) {
        StringBuilder concepts = new StringBuilder();
        for (int id : sentenceIds) {
            if (!concepts.isEmpty()) concepts.append(',');
            concepts.append("{\"sentenceId\":").append(id)
                    .append(",\"topic\":\"主题").append(id)
                    .append("\",\"question\":\"该原理的核心机制是什么？\"")
                    .append(",\"misreading\":\"该原理与参数更新完全无关\"}");
        }
        return "{\"title\":\"" + title + "\",\"concepts\":[" + concepts + "],\"suggestions\":[\"复习\"]}";
    }

    @Test
    void studyNotesCritiquePromptStatesVerbatimContractAndReturnsCleanPass() {
        when(gateway.chat(eq("CRITIC"), anyString())).thenReturn(
                "{\"passed\":true,\"feedback\":[],\"missingRequirements\":[],"
                        + "\"unsupportedClaims\":[],\"requiredTimestamps\":[]}");
        String claim = "梯度下降通过迭代更新参数来最小化损失函数。";
        var result = new AnalysisResult("梯度下降笔记", List.of(claim), List.of(
                new AnalysisResult.Evidence(120_000, "ASR", claim, claim)),
                List.of("复习迭代过程"),
                List.of(
                        new AnalysisResult.Section("outline", "大纲", List.of("梯度下降 [02:00]")),
                        new AnalysisResult.Section("keypoints", "重点", List.of(claim + " [02:00]")),
                        new AnalysisResult.Section("quiz", "自测", List.of("问：如何最小化损失？ 答：" + claim + " [02:00]")),
                        new AnalysisResult.Section("pitfalls", "易错", List.of("误读：“无需迭代”　纠正：" + claim + " [02:00]"))));

        var verdict = model.critique(context(), PLAN, result, "本模式提炼核心知识点即可，不要求覆盖全片所有主题");

        assertTrue(verdict.passed());
        assertTrue(verdict.feedback().isEmpty());
        assertTrue(verdict.missingRequirements().isEmpty());
        assertTrue(verdict.unsupportedClaims().isEmpty());
        assertTrue(verdict.requiredTimestamps().isEmpty());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("CRITIC"), prompt.capture());
        assertTrue(prompt.getValue().contains("逐字摘自"));
        assertTrue(prompt.getValue().contains("同音错字"));
        assertTrue(prompt.getValue().contains("不要求覆盖全片"));
        assertTrue(prompt.getValue().contains("本模式提炼核心知识点即可"));
        assertTrue(prompt.getValue().contains("UserGoal:"));
        assertTrue(prompt.getValue().contains("Plan:"));
        assertTrue(prompt.getValue().contains("Draft:"));
        assertTrue(prompt.getValue().contains("EvidenceCatalog:"));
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
        var choice = new LearningExcerpts.Choice(11, "更新", "影响什么？", "更新参数不会影响下一次预测结果");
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
        var choice = new LearningExcerpts.Choice(4, "学习率", "什么控制步长？", "学习率不影响步长大小");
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

    @Test
    void studyNotesCritiqueRejectsNonVerbatimClaimBeforeCallingModel() {
        String content = "梯度下降通过迭代更新参数来最小化损失函数。";
        String forgedClaim = "梯度上升用于放大损失函数";
        var draft = new AnalysisResult("标题", List.of(forgedClaim), List.of(
                new AnalysisResult.Evidence(120000, "ASR", content, forgedClaim)),
                List.of("复习"), studySections(forgedClaim, "02:00", 1));

        var verdict = model.critique(context(), PLAN, draft, FULL_LEARNING_INSTRUCTION);

        assertFalse(verdict.passed());
        assertTrue(verdict.unsupportedClaims().contains(forgedClaim));
        assertEquals(List.of(), verdict.requiredTimestamps());
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @Test
    void studyNotesCritiqueRejectsSectionCountOrTimestampMismatchBeforeCallingModel() {
        String claim = "梯度下降通过迭代更新参数来最小化损失函数。";
        var badCount = new AnalysisResult("标题", List.of(claim), List.of(
                new AnalysisResult.Evidence(120000, "ASR", claim, claim)),
                List.of("复习"), studySections(claim, "02:00", 2));
        var badTime = new AnalysisResult("标题", List.of(claim), List.of(
                new AnalysisResult.Evidence(120000, "ASR", claim, claim)),
                List.of("复习"), studySections(claim, "05:00", 1));

        var countVerdict = model.critique(context(), PLAN, badCount, FULL_LEARNING_INSTRUCTION);
        var timeVerdict = model.critique(context(), PLAN, badTime, FULL_LEARNING_INSTRUCTION);

        assertFalse(countVerdict.passed());
        assertFalse(timeVerdict.passed());
        assertEquals(List.of(), countVerdict.requiredTimestamps());
        assertEquals(List.of(), timeVerdict.requiredTimestamps());
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @Test
    void studyNotesCritiqueChecksEverySectionTimestampAndVerbatimAnswer() {
        String claim = "梯度下降通过迭代更新参数来最小化损失函数。";
        var evidence = List.of(new AnalysisResult.Evidence(120000, "ASR", claim, claim));
        var missingTimeSections = new java.util.ArrayList<>(studySections(claim, "02:00", 1));
        missingTimeSections.set(0, new AnalysisResult.Section("outline", "大纲", List.of("梯度下降主题")));
        var missingTime = new AnalysisResult("标题", List.of(claim), evidence, List.of(), missingTimeSections);
        var wrongAnswerSections = new java.util.ArrayList<>(studySections(claim, "02:00", 1));
        wrongAnswerSections.set(2, new AnalysisResult.Section("quiz", "自测",
                List.of("问：如何最小化损失？ 答：" + claim + "保证达到全局最优。 [02:00]")));
        var wrongAnswer = new AnalysisResult("标题", List.of(claim), evidence, List.of(), wrongAnswerSections);

        var timeVerdict = model.critique(context(), PLAN, missingTime, FULL_LEARNING_INSTRUCTION);
        var answerVerdict = model.critique(context(), PLAN, wrongAnswer, FULL_LEARNING_INSTRUCTION);

        assertFalse(timeVerdict.passed());
        assertTrue(timeVerdict.feedback().getFirst().contains("outline"));
        assertFalse(answerVerdict.passed());
        assertTrue(answerVerdict.feedback().getFirst().contains("quiz"));
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @Test
    void studyNotesCritiquePassesHomophoneDraftWithCleanModelPass() {
        when(gateway.chat(eq("CRITIC"), anyString())).thenReturn(
                "{\"passed\":true,\"feedback\":[],\"missingRequirements\":[],"
                        + "\"unsupportedClaims\":[],\"requiredTimestamps\":[]}");
        String content = "机和监督学习的一个关键区别在于环境可能是随机的，打个比方就像训练小狗。";
        String claim = content;
        var context = new VideoContext("s3://internal/course.mp4", "提炼核心知识", List.of(
                new VideoContext.VideoSegment(120000, 150000, content, List.of(), List.of())));
        var draft = new AnalysisResult("强化学习笔记", List.of(claim), List.of(
                new AnalysisResult.Evidence(120000, "ASR", content, claim)),
                List.of("复习强化学习与监督学习的区别"), studySections(claim, "02:00", 1));

        var verdict = model.critique(context, PLAN, draft, FULL_LEARNING_INSTRUCTION);

        assertTrue(verdict.passed());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).chat(eq("CRITIC"), prompt.capture());
        assertTrue(prompt.getValue().contains("同音错字"));
        assertTrue(prompt.getValue().contains("逐字摘自"));
    }

    private static List<AnalysisResult.Section> studySections(String claim, String time, int itemCount) {
        List<String> outline = new java.util.ArrayList<>();
        List<String> keypoints = new java.util.ArrayList<>();
        List<String> quiz = new java.util.ArrayList<>();
        List<String> pitfalls = new java.util.ArrayList<>();
        for (int i = 0; i < itemCount; i++) {
            outline.add("梯度下降主题 [" + time + "]");
            keypoints.add(claim + " [" + time + "]");
            quiz.add("问：如何最小化损失？ 答：" + claim + " [" + time + "]");
            pitfalls.add("误读：“无需迭代”　纠正：" + claim + " [" + time + "]");
        }
        return List.of(
                new AnalysisResult.Section("outline", "大纲", outline),
                new AnalysisResult.Section("keypoints", "重点", keypoints),
                new AnalysisResult.Section("quiz", "自测", quiz),
                new AnalysisResult.Section("pitfalls", "易错", pitfalls));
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
