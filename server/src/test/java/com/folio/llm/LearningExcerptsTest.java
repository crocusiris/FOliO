package com.folio.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LearningExcerptsTest {

    @Test
    void excludesDanglingLeadSentencesButKeepsConjunctionStarters() {
        List<VideoContext.VideoSegment> segments = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            segments.add(new VideoContext.VideoSegment(i * 15000, (i + 1) * 15000,
                    "第" + i + "种梯度更新方法能够稳定降低训练目标函数值。", List.of(), List.of()));
        }
        segments.add(new VideoContext.VideoSegment(200_000, 215_000,
                "分布，这会让策略犯更大的错，误差随时间不断放大。", List.of(), List.of()));
        segments.add(new VideoContext.VideoSegment(220_000, 235_000,
                "所以，我们要根据反馈调整策略并改进模型表现。", List.of(), List.of()));

        var excerpts = new LearningExcerpts(EvidenceBinder.fromSegments(segments));
        List<String> texts = excerpts.sentences().stream().map(LearningExcerpts.Sentence::text).toList();

        assertFalse(texts.contains("分布，这会让策略犯更大的错，误差随时间不断放大。"));
        assertTrue(texts.contains("所以，我们要根据反馈调整策略并改进模型表现。"));
    }

    @Test
    void ignoresExtraRewrittenAnswerAndBindsVerbatimSentence() throws Exception {
        var binder = EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(195_000, 210_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。", List.of(), List.of())));
        var excerpts = new LearningExcerpts(binder);
        String json = """
                {"title":"梯度下降","concepts":[{"sentenceId":1,"topic":"梯度下降","question":"问：如何最小化损失函数？",
                "answer":"梯度上升通过减少参数来放大损失","misreading":"梯度下降不需要更新参数"}],"suggestions":["复习"]}
                """;
        var selection = new ObjectMapper().readValue(json, LearningExcerpts.Selection.class);

        AnalysisResult result = excerpts.restore(selection, excerpts.sentences());

        String claim = "梯度下降通过迭代更新参数来最小化损失函数。";
        assertEquals(List.of(claim), result.conclusions());
        assertEquals(claim, result.evidence().getFirst().claim());
        assertEquals(claim, result.evidence().getFirst().content());
        assertEquals(List.of(195_000L), List.of(result.evidence().getFirst().timestampMs()));
        for (var section : result.sections()) {
            assertEquals(Set.of("03:15"), timestampsIn(section.items().getFirst()));
        }
    }

    @Test
    void rejectsTwoConceptsFromSameEntryWindow() {
        var binder = EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(60_000, 75_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。学习率控制每次参数更新的步长大小。", List.of(), List.of())));
        var excerpts = new LearningExcerpts(binder);
        var picked = excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(1, 2)));
        var choices = List.of(
                new LearningExcerpts.Choice(1, "梯度下降", "如何最小化损失？", "无需迭代"),
                new LearningExcerpts.Choice(2, "学习率", "什么控制步长？", "学习率与步长无关"));

        assertThrows(IllegalArgumentException.class, () -> excerpts.restore(
                new LearningExcerpts.Selection("课", choices, List.of()), picked));
    }

    @Test
    void asrAndOcrFromOneTimestampCountAsOneWindow() {
        var binder = EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(60_000, 75_000, "学习率控制步长。",
                        List.of("梯度下降迭代更新参数。"), List.of())));
        var excerpts = new LearningExcerpts(binder);
        var picked = excerpts.sentences();
        assertEquals(2, picked.size());
        var speech = new LearningExcerpts.Choice(1, "学习率", "什么控制步长？", "与步长无关");
        var slide = new LearningExcerpts.Choice(2, "梯度下降", "如何更新参数？", "无需迭代");
        var one = new LearningExcerpts.Selection("课", List.of(slide), List.of());
        assertEquals("OCR", excerpts.restore(one, picked).evidence().getFirst().source());
        assertThrows(IllegalArgumentException.class, () -> excerpts.restore(
                new LearningExcerpts.Selection("课", List.of(speech, slide), List.of()), picked));
    }

    @Test
    void minimumConceptCountUsesDistinctWindowsInsteadOfCandidateSentences() {
        var binder = EvidenceBinder.fromSegments(List.of(
                new VideoContext.VideoSegment(60_000, 75_000,
                        "梯度下降通过迭代更新参数来最小化损失函数。学习率控制每次参数更新的步长大小。", List.of(), List.of())));
        var excerpts = new LearningExcerpts(binder);
        var picked = excerpts.shortlist(new LearningExcerpts.Shortlist(List.of(1, 2)));
        var choice = new LearningExcerpts.Choice(1, "梯度下降", "如何最小化损失？", "无需迭代");

        var result = excerpts.restore(new LearningExcerpts.Selection("课", List.of(choice), List.of()), picked);

        assertEquals(1, result.conclusions().size());
        assertThrows(IllegalArgumentException.class, () -> excerpts.restore(
                new LearningExcerpts.Selection("课", List.of(choice, choice), List.of()), picked));
    }

    @Test
    void skipsFirstAsrClauseKeepsSingleAsrClauseAndFiltersOcrColumnNoise() {
        List<VideoContext.VideoSegment> segments = new ArrayList<>();
        segments.add(new VideoContext.VideoSegment(0, 15000,
                "机和监督学习的一个关键区别在于环境可能是随机的。强化学习通过与环境交互获得奖励来更新策略。",
                List.of(), List.of()));
        segments.add(new VideoContext.VideoSegment(15000, 30000,
                "梯度下降通过迭代更新参数来最小化损失函数。", List.of(), List.of()));
        for (int i = 0; i < 9; i++) {
            segments.add(new VideoContext.VideoSegment(30000 + i * 15000, 45000 + i * 15000,
                    "第" + i + "种优化算法能够稳定降低模型训练目标函数值。", List.of(), List.of()));
        }
        segments.add(new VideoContext.VideoSegment(200000, 215000, "占位转写内容不足长度。",
                List.of("第一栏标题   第二栏排版拼接噪声内容。"), List.of()));

        var excerpts = new LearningExcerpts(EvidenceBinder.fromSegments(segments));
        List<LearningExcerpts.Sentence> sentences = excerpts.sentences();
        List<String> texts = sentences.stream().map(LearningExcerpts.Sentence::text).toList();

        assertTrue(sentences.size() >= 10);
        assertFalse(texts.contains("机和监督学习的一个关键区别在于环境可能是随机的。"));
        assertTrue(texts.contains("强化学习通过与环境交互获得奖励来更新策略。"));
        assertTrue(texts.contains("梯度下降通过迭代更新参数来最小化损失函数。"));
        assertTrue(texts.stream().noneMatch(t -> t.contains("第一栏标题")));
        for (int i = 0; i < sentences.size(); i++) {
            assertEquals(i + 1, sentences.get(i).sentenceId());
        }
    }

    private static Set<String> timestampsIn(String text) {
        var matcher = Pattern.compile("\\[(\\d+):(\\d\\d)\\]").matcher(text);
        Set<String> found = new HashSet<>();
        while (matcher.find()) found.add(matcher.group(1) + ":" + matcher.group(2));
        return found;
    }
}
