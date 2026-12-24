package com.folio.llm;

import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LearningDraftTest {

    @Test
    void restoreBuildsLearningSectionsWithClaimAnswersAndServerTimestamps() {
        LearningDraft draft = new LearningDraft(
                "  深度学习学习笔记  ",
                List.of(
                        new LearningDraft.Concept(
                                "  梯度下降 [99:99] ",
                                "  梯度下降通过迭代更新参数来最小化损失函数。  ",
                                List.of(1, 2, 1),
                                "  问：梯度下降的目标是什么？ [99:99] ",
                                "  把梯度下降当成一次性求解。 [99:99] "),
                        new LearningDraft.Concept(
                                "学习率",
                                "学习率控制每次参数更新的步长。",
                                List.of(3),
                                "学习率控制什么？",
                                "忽略学习率对训练稳定性的影响。")),
                List.of("  结合损失曲线复习。  "));

        AnalysisResult result = draft.restore(binder());

        assertEquals("深度学习学习笔记", result.title());
        assertEquals(List.of(
                "梯度下降通过迭代更新参数来最小化损失函数。",
                "学习率控制每次参数更新的步长。"), result.conclusions());
        assertEquals(List.of("结合损失曲线复习。"), result.suggestions());
        assertEquals(3, result.evidence().size());
        assertEquals(120_000, result.evidence().get(0).timestampMs());
        assertEquals(247_000, result.evidence().get(2).timestampMs());

        assertEquals(List.of("outline", "keypoints", "quiz", "pitfalls"),
                result.sections().stream().map(AnalysisResult.Section::key).toList());
        assertEquals(List.of("知识点大纲", "重点难点", "自测题", "易错点"),
                result.sections().stream().map(AnalysisResult.Section::title).toList());
        assertEquals(List.of("梯度下降 [02:00]", "学习率 [04:07]"), result.sections().get(0).items());
        assertEquals(List.of(
                "梯度下降通过迭代更新参数来最小化损失函数。 [02:00]",
                "学习率控制每次参数更新的步长。 [04:07]"), result.sections().get(1).items());
        assertEquals(List.of(
                "问：梯度下降的目标是什么？ 答：梯度下降通过迭代更新参数来最小化损失函数。 [02:00]",
                "问：学习率控制什么？ 答：学习率控制每次参数更新的步长。 [04:07]"),
                result.sections().get(2).items());
        assertEquals(List.of(
                "把梯度下降当成一次性求解。 [02:00]",
                "忽略学习率对训练稳定性的影响。 [04:07]"), result.sections().get(3).items());
    }

    @Test
    void fromSegmentsSkipsPunctuationAndSymbolOnlyEntries() {
        EvidenceBinder filtered = EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(60_000, 60_032, ".", List.of("...", "——", "   "), List.of()),
                new VideoContext.VideoSegment(90_000, 90_032, "。！？", List.of(), List.of()),
                new VideoContext.VideoSegment(120_000, 180_000, "有效讲解内容", List.of("Slide Title"), List.of())));

        assertEquals(2, filtered.entries().size());
        assertEquals("有效讲解内容", filtered.entries().get(0).content());
        assertEquals("[02:00]", filtered.entries().get(0).time());
        assertEquals("Slide Title", filtered.entries().get(1).content());
    }

    @Test
    void restoreRejectsNullBlankAndMissingFields() {
        assertInvalid(new LearningDraft(null, List.of(concept()), List.of()));
        assertInvalid(new LearningDraft(" ", List.of(concept()), List.of()));
        assertInvalid(new LearningDraft("学习笔记", null, List.of()));
        assertInvalid(new LearningDraft("学习笔记", List.of(), List.of()));
        assertInvalid(new LearningDraft("学习笔记", Collections.singletonList(null), List.of()));
        assertInvalid(new LearningDraft("学习笔记", List.of(concept()), null));
        assertInvalid(new LearningDraft("学习笔记", List.of(concept()), Collections.singletonList(null)));
        assertInvalid(new LearningDraft("学习笔记", List.of(concept()), List.of(" ")));

        assertInvalid(draftWith(concept(null, "结论", List.of(1), "问题？", "易错点")));
        assertInvalid(draftWith(concept("[01:00]", "结论", List.of(1), "问题？", "易错点")));
        assertInvalid(draftWith(concept("主题", " ", List.of(1), "问题？", "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", null, "问题？", "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", List.of(), "问题？", "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", Collections.singletonList(null), "问题？", "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", List.of(1), null, "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", List.of(1), "问：", "易错点")));
        assertInvalid(draftWith(concept("主题", "结论", List.of(1), "问题？", " ")));
    }

    @Test
    void restoreRejectsDuplicateClaimsAfterTrimming() {
        LearningDraft draft = new LearningDraft("学习笔记", List.of(
                concept("主题一", "相同结论", List.of(1), "问题一？", "易错点一"),
                concept("主题二", "  相同结论  ", List.of(3), "问题二？", "易错点二")), List.of());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> draft.restore(binder()));

        assertTrue(error.getMessage().contains("结论不能重复"));
    }

    @Test
    void restoreDelegatesUnknownEvidenceIdsToEvidenceBinder() {
        LearningDraft draft = draftWith(concept("主题", "结论", List.of(99), "问题？", "易错点"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> draft.restore(binder()));

        assertTrue(error.getMessage().contains("证据 ID 越界"));
    }

    @Test
    void restoreRejectsMissingBinder() {
        assertThrows(IllegalArgumentException.class, () -> draftWith(concept()).restore(null));
    }

    private static void assertInvalid(LearningDraft draft) {
        assertThrows(IllegalArgumentException.class, () -> draft.restore(binder()));
    }

    private static LearningDraft draftWith(LearningDraft.Concept concept) {
        return new LearningDraft("学习笔记", List.of(concept), List.of());
    }

    private static LearningDraft.Concept concept() {
        return concept("主题", "结论", List.of(1), "问题？", "易错点");
    }

    private static LearningDraft.Concept concept(
            String topic, String claim, List<Integer> evidenceIds, String question, String pitfall) {
        return new LearningDraft.Concept(topic, claim, evidenceIds, question, pitfall);
    }

    private static EvidenceBinder binder() {
        return EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(
                        120_000,
                        180_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。",
                        List.of("Gradient descent: minimize loss"),
                        List.of()),
                new VideoContext.VideoSegment(
                        247_000,
                        260_000,
                        "学习率控制每次参数更新的步长。",
                        List.of(),
                        List.of())));
    }
}
