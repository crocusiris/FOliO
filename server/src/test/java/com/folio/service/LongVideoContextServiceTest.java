package com.folio.service;

import com.folio.dto.AgentState;
import com.folio.dto.AnalysisMode;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoContext.VideoSegment;
import com.folio.llm.VideoAgentModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class LongVideoContextServiceTest {
    private static final long WINDOW = 300_000L;
    private static final String GOAL = "概括整门课程的内容，按顺序列出所有章节";
    private final AgentTelemetry telemetry = mock(AgentTelemetry.class);
    private final AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
    private final VideoChunkingService chunking = mock(VideoChunkingService.class);
    private final VideoEvidenceRetrievalService retrieval = mock(VideoEvidenceRetrievalService.class);
    private final LongVideoContextService service = new LongVideoContextService(
            telemetry, checkpoints, chunking, retrieval);

    @ParameterizedTest
    @ValueSource(strings = {GOAL, "理解视频核心内容，提炼关键结论，并给出带时间戳的证据和可执行建议",
            "生成结构化学习笔记，按章节提炼知识点", "总结这个视频", "会议纪要", "操作手册",
            "Summarize the entire lecture", "逐章总结", "全片概要", "针对整门课程生成学习笔记", "只要全片摘要",
            "概括整门课程，只要摘要。", "仅总结每个章节", "总结全片，只要学习笔记"})
    void overviewIncludesAllFiveChunksInOrderWithoutUsingGeneratedTextAsEvidence(String goal) {
        var context = course(goal);
        var chunks = chunks(context);
        when(chunking.build(context.segments())).thenReturn(chunks);

        var selected = service.selectRelevant(7L, context);

        assertThat(selected).isEqualTo(context);
        verify(retrieval).index(7L, chunks);
        verifyNoMoreInteractions(retrieval);
        verify(checkpoints).saveChunks(7L, chunks);
        verify(telemetry).valueCurrent("overviewChunks", 5);
        verify(telemetry).valueCurrent("overviewSelectedChunks", 5);
        verify(telemetry).valueCurrent("overviewCoverage", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"事务的原子性是什么？", "仅总结第三章", "总结视频中关于索引的内容",
            "给出 [15:00] 之后两分钟的学习笔记", "原始目标：总结全片\n当前追问：索引的用途是什么？",
            "针对整门课程的第三章生成学习笔记", "只要全片中事务的摘要", "全片只关注索引，整理学习笔记",
            "针对事务生成学习笔记", "只要全片前十分钟的摘要"})
    void focusedGoalKeepsRetrievalRanking(String goal) {
        var context = course(goal);
        var chunks = chunks(context);
        when(checkpoints.loadChunks(7L)).thenReturn(chunks);
        when(retrieval.retrieve(7L, goal, chunks)).thenReturn(List.of(context.segments().getLast()));

        var selected = service.selectRelevant(7L, context);

        assertThat(selected.segments()).containsExactly(context.segments().getLast());
        verifyNoInteractions(chunking);
    }

    @Test
    void manualSearchBypassesOverviewEvenIfQueryMentionsWholeVideo() {
        var context = course(GOAL);
        var chunks = chunks(context);
        when(checkpoints.loadChunks(7L)).thenReturn(chunks);
        service.searchEvidence(7L, context);
        verify(retrieval).search(7L, GOAL, chunks);
        verifyNoInteractions(chunking);
    }

    @Test
    void recoveredAudioInvalidatesOldChunkIndexAndItsVectors() {
        var context = course(GOAL);
        var fresh = chunks(context);
        var stale = new java.util.ArrayList<>(fresh);
        stale.set(0, chunk(0, List.of(new VideoSegment(0L, 1_000L, "", List.of("旧画面"), List.of()))));
        when(checkpoints.loadChunks(7L)).thenReturn(stale);
        when(chunking.build(context.segments())).thenReturn(fresh);

        service.searchEvidence(7L, context);

        verify(checkpoints).saveChunks(7L, fresh);
        verify(retrieval).index(7L, fresh);
        verify(retrieval).search(7L, GOAL, fresh);
        verify(telemetry).incrementCurrent("staleChunkCheckpoints", 1);
    }

    @Test
    void denseOpeningAndOversizedOcrCannotCrowdOutLaterWindowsOrExceedBudget() {
        var dense = new VideoSegment(0, 1_000, "学".repeat(28_000), List.of("图".repeat(29_000)), List.of());
        var data = new java.util.ArrayList<>(course(GOAL).segments());
        data.set(0, dense);
        var context = new VideoContext("lesson", GOAL, data);
        when(checkpoints.loadChunks(7L)).thenReturn(chunks(context));

        var selected = service.selectRelevant(7L, context);

        assertThat(selected.segments()).extracting(VideoSegment::startMs)
                .containsExactly(0L, WINDOW, WINDOW * 2, WINDOW * 3, WINDOW * 4);
        assertThat(selected.segments().stream().mapToInt(WholeVideoOverview::length).sum()).isLessThanOrEqualTo(24_000);
        var first = selected.segments().getFirst();
        assertThat(first.transcript()).isNotBlank();
        assertThat(first.ocrTexts()).hasSize(1);
        assertThat(dense.transcript()).startsWith(first.transcript());
        assertThat(dense.ocrTexts().getFirst()).startsWith(first.ocrTexts().getFirst());
    }

    @Test
    void unequalWindowsKeepOriginalSegmentsWhenEverythingFits() {
        var opening = segment(0, "讲".repeat(20_000));
        var closing = segment(WINDOW * 3, "回顾");
        var gap = segment(WINDOW, "");
        var context = new VideoContext("lesson", GOAL, List.of(opening, gap, closing));
        when(checkpoints.loadChunks(7L)).thenReturn(List.of(chunk(0, List.of(opening)),
                chunk(WINDOW, List.of(gap)), chunk(WINDOW * 3, List.of(closing))));

        assertThat(service.selectRelevant(7L, context).segments()).containsExactly(opening, closing);
        verify(telemetry).valueCurrent("overviewChunks", 2);
        verify(telemetry).valueCurrent("overviewCoverage", 1);
    }

    @Test
    void critiqueRankingCanReplaceAKeywordHitWithoutLosingOtherWindows() {
        var keyword = segment(0, "重点关键词");
        var correction = segment(60_000, "补充");
        var closing = segment(WINDOW, "结尾");
        var blocks = List.of(chunk(0, List.of(keyword, correction)), chunk(WINDOW, List.of(closing)));
        assertThat(WholeVideoOverview.select(blocks, 7, List.of(), List.of()).segments())
                .containsExactly(keyword, closing);
        assertThat(WholeVideoOverview.select(blocks, 7, List.of(), List.of(correction, keyword)).segments())
                .containsExactly(correction, closing);
    }

    @Test
    void recapUsesActualOcrEvenWhenSameTimestampHasLongerSpeech() {
        var mixed = new VideoSegment(0, 1_000L, "同一窗口另有更长的语音", List.of("画面重点"), List.of());
        var context = new VideoContext("lesson", GOAL, List.of(mixed, segment(WINDOW, "结尾")));
        var result = new AnalysisResult("课程", List.of("重点"),
                List.of(new AnalysisResult.Evidence(0, "OCR", "画面重点", "重点")),
                List.of(), List.of(new AnalysisResult.Section("quiz", "自测题", List.of("问题"))));

        var annotated = WholeVideoOverview.withRecap(context, result);

        assertThat(annotated.sections().getFirst().items()).containsExactly(
                "[00:00] 画面「画面重点」", "[05:00] 语音「结尾」");
        assertThat(annotated.sections().getLast()).isEqualTo(result.sections().getFirst());
        assertThat(WholeVideoOverview.withRecap(context, annotated)).isEqualTo(annotated);
    }

    @Test
    void criticRequestsTakePriorityWithoutDroppingOtherBlocks() {
        var sample = segment(0L, "重点".repeat(4_000));
        var target = segment(60_000L, "遗漏".repeat(4_000));
        var last = segment(WINDOW, "其他".repeat(8_000));
        var context = new VideoContext("lesson", GOAL, List.of(sample, target, last));
        var chunks = List.of(chunk(0L, List.of(sample, target)), chunk(WINDOW, List.of(last)));
        when(checkpoints.loadChunks(7L)).thenReturn(chunks);
        var selected = service.selectRelevant(7L, context);
        assertThat(selected.segments()).contains(sample).doesNotContain(target);

        var concern = new AgentState.CriticResult(false, List.of(), List.of(), List.of(), List.of(61_000L));
        var refined = service.refineForCritique(7L, context, selected, concern);

        assertThat(refined.segments()).contains(target, last).doesNotContain(sample);
        assertThat(refined.userGoal()).isEqualTo(GOAL);
        verify(retrieval).retrieve(eq(7L), anyString(), eq(chunks));
    }

    @Test
    void entireReportIncludesTimeLinkedExcerptsEvenWhenWriterChoosesOnlyOpeningClaim() {
        var course = course(GOAL);
        var context = new VideoContext("lesson", GOAL, course.segments(), List.of(),
                Set.of(VideoContext.Branch.ASR), List.of());
        when(checkpoints.loadChunks(7L)).thenReturn(chunks(context));
        var model = mock(VideoAgentModel.class);
        var loop = loop(model);
        var plan = new AgentState.AgentPlan(GOAL, List.of("归纳课程要点"));
        var result = new AnalysisResult("课程回顾", List.of("主题一"),
                List.of(new AnalysisResult.Evidence(0, "ASR", "主题一", "主题一")), List.of(), List.of());
        var passed = new AgentState.CriticResult(true, List.of(), List.of(), List.of(), List.of());
        when(telemetry.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(0, 0));
        when(model.plan(context, "")).thenReturn(plan);
        when(model.execute(context, plan, null, "")).thenReturn(result);
        when(model.critique(eq(context), eq(plan), any(), eq(""))).thenReturn(passed);

        var state = loop.run(7L, context);

        assertThat(state.result().evidence()).isEqualTo(result.evidence());
        assertThat(state.result().sections().getFirst().items()).containsExactly(
                "[00:00] 语音「主题一」", "[05:00] 语音「主题二」", "[10:00] 语音「主题三」",
                "[15:00] 语音「主题四」", "[20:00] 画面「主题五」");
        assertThat(state.result().toMarkdown()).doesNotContain("模型编写的摘要");
        assertThat(state.incompleteBranches()).containsExactly(VideoContext.Branch.ASR);
        verify(checkpoints).saveResult(7L, state, AnalysisMode.GENERAL);

        verify(checkpoints).saveExecutionState(eq(7L), argThat(draft ->
                draft.incompleteBranches().contains(VideoContext.Branch.ASR)), eq(AnalysisMode.GENERAL));
        verify(checkpoints).saveCriticState(7L, state, AnalysisMode.GENERAL);
        when(checkpoints.loadCriticState(7L, GOAL, AnalysisMode.GENERAL)).thenReturn(state);
        assertThat(loop.run(7L, context)).isEqualTo(state);
        verify(checkpoints, times(2)).saveResult(7L, state, AnalysisMode.GENERAL);
        verify(model).execute(context, plan, null, "");

        // Recovery after a crash must replace even a terminal Critic checkpoint.
        when(model.plan(course, "")).thenReturn(plan);
        when(model.execute(course, plan, null, "")).thenReturn(result);
        when(model.critique(eq(course), eq(plan), any(), eq(""))).thenReturn(passed);
        assertThat(loop.run(7L, course).incompleteBranches()).isEmpty();
        verify(checkpoints).discardExecution(7L, GOAL, AnalysisMode.GENERAL);
        verify(model).execute(course, plan, null, "");

        clearInvocations(checkpoints);
        loop.runFollowUp(7L, course, null);
        verify(checkpoints).loadChunks(7L);
        verifyNoMoreInteractions(checkpoints);
    }

    @Test
    void spentChunkBudgetStopsBeforePlanner() {
        var context = course(GOAL);
        when(chunking.build(context.segments())).thenReturn(chunks(context));
        when(telemetry.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(50_001, 0));
        var model = mock(VideoAgentModel.class);
        assertThatThrownBy(() -> loop(model).run(context)).isInstanceOf(AgentLoopService.BudgetExceededException.class);
        verifyNoInteractions(model);
    }

    private AgentLoopService loop(VideoAgentModel model) {
        return new AgentLoopService(model, service, checkpoints, telemetry, new EvidenceVerificationService(),
                mock(TaskEventService.class), 2, 30_000L, 50_000L, 0);
    }

    private VideoContext course(String goal) {
        return new VideoContext("lesson", goal, List.of(
                segment(0, "主题一"), segment(WINDOW, "主题二"), segment(WINDOW * 2, "主题三"),
                segment(WINDOW * 3, "主题四"),
                new VideoSegment(WINDOW * 4, WINDOW * 4 + 1_000L, "", List.of("主题五"), List.of())));
    }

    private VideoSegment segment(long start, String text) {
        return new VideoSegment(start, start + 15_000L, text, List.of(), List.of());
    }

    private List<VideoChunk> chunks(VideoContext context) {
        return IntStream.range(0, context.segments().size())
                .mapToObj(i -> chunk(WINDOW * i, List.of(context.segments().get(i)))).toList();
    }

    private VideoChunk chunk(long start, List<VideoSegment> segments) {
        return new VideoChunk(start, start + WINDOW, "模型编写的摘要", List.of("重点"), segments, List.of());
    }
}
