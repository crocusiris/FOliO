package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisMode;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoEvidenceHit;
import com.folio.llm.LlmGateway;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FollowUpServiceTest {

    private final VideoEvidenceHit stackHit = new VideoEvidenceHit(
            522_000, 582_000, "ASR+OCR", "迭代遍历使用显式栈",
            "迭代版本用一个栈把右子树先存起来", List.of("前序遍历：根节点、左子树、右子树"));

    @Test
    void answerPromptUsesBackgroundOnlyForContextAndCurrentEvidenceForCitations() {
        AgentState previous = mock(AgentState.class, RETURNS_DEEP_STUBS);
        when(previous.result().toMarkdown()).thenReturn("旧笔记结论 [00:15]，旧原话不应引用。");
        VideoEvidenceHit ocrHit = new VideoEvidenceHit(
                600_000, 660_000, "OCR", "画面标题", "", List.of("根节点、左子树、右子树"));

        String prompt = FollowUpService.answerPrompt(
                "学习树遍历", previous,
                List.of("问：以前怎么答？\n答：旧回答 [1:02:03]"),
                List.of(stackHit, ocrHit), "迭代版怎么写？");

        assertThat(prompt)
                .contains("已有分析（仅供理解问题背景，禁止作为事实、引用或原话来源）")
                .contains("此前追问（仅供理解问题背景，禁止作为事实、引用或原话来源）")
                .contains("本次召回的视频证据片段（唯一事实、引用与原话来源）")
                .contains("片段 1，起始时间标识：[08:42]，结束时间：09:42")
                .contains("片段 2，起始时间标识：[10:00]，结束时间：11:00")
                .contains("当前 ASR 原话：迭代版本用一个栈把右子树先存起来")
                .contains("OCR 画面文字（非口述，不可作为原话引用）：根节点、左子树、右子树")
                .contains("学生的原始追问：迭代版怎么写？")
                .doesNotContain("[00:15]", "[1:02:03]", "旧回答 [", "旧笔记结论 [");
    }

    @Test
    @SuppressWarnings("unchecked")
    void answerRetrievesWithTheQuestionThenStreamsTokens() {
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        LongVideoContextService longContext = mock(LongVideoContextService.class);
        AgentLoopService agentLoop = mock(AgentLoopService.class);
        LlmGateway gateway = mock(LlmGateway.class);
        VideoContext context = new VideoContext("lesson.mp4", "", List.of(
                new VideoContext.VideoSegment(522_000, 582_000, "迭代版本用一个栈", List.of(), List.of())));
        when(checkpoints.loadContext(7L)).thenReturn(context);
        when(agentLoop.executeWithinBudget(any())).thenAnswer(call -> ((Supplier<Object>) call.getArgument(0)).get());
        when(longContext.searchEvidence(eq(7L), any())).thenReturn(List.of(stackHit));
        when(gateway.streamChat(eq("FOLLOW_UP_ANSWER"), anyString(), anyString(), any())).thenAnswer(call -> {
            Consumer<String> onToken = call.getArgument(3);
            onToken.accept("迭代版本用一个栈把右子树先存起来 ");
            onToken.accept("[08:42]");
            return "迭代版本用一个栈把右子树先存起来 [08:42]";
        });
        FollowUpService service = new FollowUpService(checkpoints, longContext, agentLoop, gateway,
                mock(AgentTelemetry.class), mock(AnalysisHistoryService.class), new ObjectMapper());
        List<String> tokens = new ArrayList<>();
        List<List<VideoEvidenceHit>> evidence = new ArrayList<>();

        FollowUpService.Answer answer = service.answer(7L, "学习笔记", "迭代版怎么写？", AnalysisMode.LEARNING,
                new FollowUpService.Listener() {
                    @Override
                    public void onEvidence(List<VideoEvidenceHit> hits) {
                        evidence.add(hits);
                    }

                    @Override
                    public void onToken(String token) {
                        tokens.add(token);
                    }
                });

        assertThat(evidence).containsExactly(List.of(stackHit));
        assertThat(tokens).containsExactly("迭代版本用一个栈把右子树先存起来 ", "[08:42]");
        assertThat(answer.supportRate()).isEqualTo(1.0);
        assertThat(answer.citations()).hasSize(1);
        verify(gateway, never()).chat(anyString(), anyString());

        when(gateway.streamChat(eq("FOLLOW_UP_ANSWER"), anyString(), anyString(), any())).thenReturn(
                "迭代版本用一个栈把右子树先存起来 [08:42]。本视频讲解火星的公转周期 [08:44]。");
        FollowUpService.Answer mixed = service.answer(7L, null, "本视频讲什么？", AnalysisMode.GENERAL, null);
        assertThat(mixed.citations()).extracting(FollowUpService.Citation::supported).containsExactly(true, false);
        assertThat(mixed.supportRate()).isEqualTo(0.5);
        // 快速路径不走 Function Calling，避免每次工具调用再触发一次检索规划。
        verify(gateway, never()).chatWithTools(anyString(), anyString(), anyString(), any(), any(), anyInt());
    }
}
