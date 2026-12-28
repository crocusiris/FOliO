package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.VideoEvidenceHit;
import com.folio.llm.LlmGateway;
import com.folio.service.FollowUpService.Citation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FollowUpCitationVerifierTest {

    private final LlmGateway gateway = mock(LlmGateway.class);
    private final FollowUpCitationVerifier verifier = new FollowUpCitationVerifier(gateway, new ObjectMapper());
    private final VideoEvidenceHit indexes = new VideoEvidenceHit(0, 15_000, "ASR",
            "本视频讲解火星的公转周期", "索引可以提高查询速度。创建了 3 个索引。", List.of());
    private final VideoEvidenceHit atomicity = new VideoEvidenceHit(15_300, 30_000, "ASR+OCR",
            "", "事务保证原子性。", List.of("操作全部成功或全部失败"));
    private final List<VideoEvidenceHit> hits = List.of(indexes, atomicity);

    @Test
    void ignoresRetrievalSnippetAndDoesNotBorrowAdjacentSourceOrNearbyTimestamps() {
        List<Citation> citations = verifier.verify(
                "本视频讲解火星的公转周期。[00:00]。索引可以提高查询速度 [00:15]。操作全部成功或全部失败 [00:18]。事务保证原子性 [00:31]", hits);

        assertThat(citations).extracting(Citation::label)
                .containsExactly("[00:00]", "[00:15]", "[00:18]", "[00:31]");
        assertThat(citations).extracting(Citation::supported).containsExactly(false, false, false, false);
        verifyNoInteractions(gateway);
    }

    @Test
    void acceptsOnlyTheDisplayedStartEvenWhenEveryClaimIsVerbatim() {
        assertThat(FollowUpService.answerPrompt("", null, List.of(), hits, "事务是什么？"))
                .contains("起始时间标识：[00:15]，结束时间：00:30");
        assertThat(verifier.verify("事务保证原子性 [00:14][00:15][00:16][00:29][00:30]", hits))
                .extracting(Citation::supported).containsExactly(false, true, false, false, false);
        verifyNoInteractions(gateway);
    }

    @Test
    void sameSecondMustSupportEveryFactRegardlessOfOrderOrLabelFormat() {
        List<Citation> citations = verifier.verify(
                "事务保证原子性 [00:15]。本视频讲解火星的公转周期 [0:00:15]。索引可以提高查询速度 [00:00]。", hits);
        assertThat(citations).containsExactly(new Citation("[00:15]", 15_000, false), new Citation("[00:00]", 0, true));
        assertThat(verifier.verify("火星上有海洋。索引可以提高查询速度[00:00]", hits))
                .containsExactly(new Citation("[00:00]", 0, false));
        assertThat(verifier.verify("事务保证原子性[00:15]。操作全部成功或全部失败[00:15]", hits))
                .containsExactly(new Citation("[00:15]", 15_000, true));
        verifyNoInteractions(gateway);
    }

    @Test
    void checksSharedClaimsAndRejectsEmptyReferencesOrNoEvidence() {
        assertThat(verifier.verify("**事务保证原子性**。[00:15][00:00]", hits)).extracting(Citation::supported)
                .containsExactly(true, false);
        assertThat(verifier.verify("[00:00]", hits)).containsExactly(new Citation("[00:00]", 0, false));
        assertThat(verifier.verify("索引可以提高查询速度 [00:00]", List.of()))
                .containsExactly(new Citation("[00:00]", 0, false));
        assertThat(verifier.verify("没有匹配到证据", hits)).isEmpty();
        verifyNoInteractions(gateway);
    }

    @Test
    void markdownListsDoNotChangeClaimsOrCodeOperators() {
        assertThat(verifier.verify("1. **索引可以提高查询速度** [00:00]\n2. 事务保证原子性 [00:15]", hits))
                .extracting(Citation::supported).containsExactly(true, true);
        VideoEvidenceHit expression = new VideoEvidenceHit(0, 3_000, "OCR", "", "", List.of("2**3"));
        assertThat(verifier.verify("23 [00:00]", List.of(expression))).extracting(Citation::supported)
                .containsExactly(false);
        verifyNoInteractions(gateway);
    }

    @Test
    void hourStampsAndInvalidSecondsAreHandled() {
        VideoEvidenceHit lateHit = new VideoEvidenceHit(3_720_000, 3_780_000, "ASR", "", "回顾前序遍历", List.of());

        assertThat(verifier.verify("回顾前序遍历 [1:02:00][1:02:30] 和 [02:75] [999999999999999999999:01]", List.of(lateHit)))
                .containsExactly(new Citation("[1:02:00]", 3_720_000, true), new Citation("[1:02:30]", 3_750_000, false));
    }

    @Test
    void rejectsNumbersPolarityAndOcrPresentedAsSpeechBeforeSemanticReview() {
        assertThat(verifier.verify("创建了 4 个索引[00:00]。事务不保证原子性[00:15]", hits))
                .extracting(Citation::supported).containsExactly(false, false);
        assertThat(verifier.verify("老师说“操作全部成功或全部失败”[00:15]", hits))
                .extracting(Citation::supported).containsExactly(false);
        verifyNoInteractions(gateway);
    }

    @Test
    void skipsModelForChecksAtAnAlreadyRejectedPointWithoutReusingItsId() {
        when(gateway.chat(eq("FOLLOW_UP_CRITIC"), anyString())).thenAnswer(call -> {
            assertThat((String) call.getArgument(1)).contains("\"id\":0,\"timestampMs\":15000")
                    .doesNotContain("索引能提高查询速度");
            return """
                    {"checks":[{"id":0,"supported":true,"quote":"事务保证原子性"}]}
                    """;
        });
        assertThat(verifier.verify("索引能提高查询速度 [00:00]。火星的公转周期 [00:00]。事务保证了原子性 [00:15]", hits))
                .extracting(Citation::supported).containsExactly(false, true);
        verify(gateway).chat(eq("FOLLOW_UP_CRITIC"), anyString());
    }

    @Test
    void reviewsOnlyPlausibleParaphrasesInOneBoundedRound() {
        when(gateway.chat(eq("FOLLOW_UP_CRITIC"), anyString())).thenAnswer(call -> {
            String prompt = call.getArgument(1);
            assertThat(prompt).contains("索引能提高查询速度", "索引可以提高查询速度", "事务依赖原子性", "事务保证原子性")
                    .doesNotContain("火星", "操作全部成功或全部失败");
            assertThat(AgentExecutionBudget.remainingMillis()).isBetween(1L, 10_000L);
            return """
                    {"checks":[{"id":0,"supported":true,"quote":"索引可以提高查询速度"},
                               {"id":1,"supported":false,"quote":""}]}
                    """;
        });
        List<Citation> citations = verifier.verify("索引能提高查询速度 [00:00]。事务依赖原子性 [00:15]", hits);
        assertThat(citations).extracting(Citation::supported).containsExactly(true, false);
        verify(gateway).chat(eq("FOLLOW_UP_CRITIC"), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not-json", "{}", "{\"checks\":[]}",
            "{\"checks\":[{\"id\":0,\"supported\":true,\"quote\":\"编造的片段\"}]}",
            "{\"checks\":[{\"id\":0,\"supported\":true,\"quote\":\"事务保证原子性\"}]}",
            "{\"checks\":[{\"id\":0,\"supported\":true,\"quote\":\"索引可以提高查询速度\"},{\"id\":0,\"supported\":false}]}",
            "{\"checks\":[{\"id\":0,\"supported\":\"true\",\"quote\":\"索引可以提高查询速度\"}]}"
    })
    void malformedReviewAndFabricatedQuotesCannotProduceSupportedCitations(String response) {
        when(gateway.chat(eq("FOLLOW_UP_CRITIC"), anyString())).thenReturn(response);
        assertThat(verifier.verify("索引能提高查询速度[00:00]", hits))
                .containsExactly(new Citation("[00:00]", 0, false));
    }

    @Test
    void reviewTimeoutKeepsVerbatimCitationsAndRejectsUnverifiedOnes() {
        when(gateway.chat(eq("FOLLOW_UP_CRITIC"), anyString()))
                .thenThrow(new AgentExecutionBudget.DeadlineExceededException("timeout"));
        assertThat(verifier.verify("索引能提高查询速度[00:00]。事务保证原子性[00:15]", hits))
                .extracting(Citation::supported).containsExactly(false, true);
        verify(gateway).chat(eq("FOLLOW_UP_CRITIC"), anyString());
    }
}
