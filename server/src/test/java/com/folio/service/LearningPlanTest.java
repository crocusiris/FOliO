package com.folio.service;

import com.folio.dto.AgentState;
import com.folio.dto.AnalysisMode;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import com.folio.llm.VideoAgentModel;
import com.folio.service.mode.ModeRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LearningPlanTest {
    @Test
    void keepsUserScopeAcrossCriticRejectionAndEvidenceRefresh() {
        var model = mock(VideoAgentModel.class);
        var retrieval = mock(LongVideoContextService.class);
        var telemetry = mock(AgentTelemetry.class);
        var verifier = mock(EvidenceVerificationService.class);
        var loop = new AgentLoopService(model, retrieval, mock(AgentCheckpointService.class), telemetry,
                verifier, mock(TaskEventService.class), 2, 30000L, 50000L, 0);
        var profile = new ModeRegistry().of(AnalysisMode.LEARNING);
        String goal = "只讲贝叶斯公式的条件概率，给一道自测题";
        var context = new VideoContext("lesson", goal, List.of(
                new VideoContext.VideoSegment(0, 1000, "条件概率", List.of("目录另有马尔可夫链"), List.of())));
        var evidence = new AnalysisResult.Evidence(0, "ASR", "条件概率", "条件概率");
        var result = new AnalysisResult("复习", List.of("条件概率"), List.of(evidence), List.of("复习"),
                profile.requiredSectionKeys().stream()
                        .map(k -> new AnalysisResult.Section(k, k, List.of("条件概率"))).toList());
        var rejected = new AgentState.CriticResult(false, List.of(), List.of("缺少题解"), List.of(), List.of());
        when(telemetry.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(0, 0));
        when(retrieval.selectRelevant(null, context)).thenReturn(context);
        when(retrieval.refineForCritique(null, context, context, rejected)).thenReturn(context);
        when(model.execute(eq(context), any(), any(), eq(profile.executeInstruction()))).thenReturn(result);
        when(model.critique(eq(context), any(), eq(result), eq(profile.criticInstruction()))).thenReturn(rejected);
        when(verifier.verify(context, evidence)).thenReturn(
                new EvidenceVerificationService.Verdict(EvidenceVerificationService.Method.EXACT, 1));
        when(verifier.supportsClaim(context, "条件概率", evidence)).thenReturn(true);

        var state = loop.run(null, context, profile);
        assertEquals(goal, state.plan().understoodGoal());
        assertFalse(state.plan().tasks().toString().contains("马尔可夫链"));
        verify(model, never()).plan(any(), anyString());
        verify(model, never()).replan(any(), any(), any(), anyString());
        verify(model).execute(context, state.plan(), rejected, profile.executeInstruction());
        verify(retrieval).refineForCritique(null, context, context, rejected);
        assertEquals(2, state.round());
        assertFalse(state.critique().passed(), "A revised draft still needs an independent positive verdict");
    }
}
