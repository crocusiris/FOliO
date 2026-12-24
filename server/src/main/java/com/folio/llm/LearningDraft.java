package com.folio.llm;

import com.folio.dto.AnalysisResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

record LearningDraft(String title, List<Concept> concepts, List<String> suggestions) {

    private static final Pattern TRAILING_TIMESTAMPS =
            Pattern.compile("(?:\\s*\\[\\d{1,3}:\\d{2}\\])+\\s*$");
    private static final Pattern QUESTION_PREFIX =
            Pattern.compile("^(?:问[:：]|Q\\d+[:：.])\\s*", Pattern.CASE_INSENSITIVE);

    record Concept(String topic, String claim, List<Integer> evidenceIds, String question, String pitfall) { }

    AnalysisResult restore(EvidenceBinder binder) {
        if (binder == null) throw new IllegalArgumentException("证据绑定器不能为空");
        String normalizedTitle = requireText(title, "标题");
        List<Concept> normalizedConcepts = normalizeConcepts(concepts);
        List<String> normalizedSuggestions = normalizeSuggestions(suggestions);

        AnalysisResult restored = binder.restore(new EvidenceBinder.Draft(
                normalizedTitle,
                normalizedConcepts.stream().map(Concept::claim).toList(),
                normalizedConcepts.stream()
                        .map(concept -> new EvidenceBinder.Binding(concept.claim(), concept.evidenceIds()))
                        .toList(),
                normalizedSuggestions,
                List.of()));

        List<String> outline = new ArrayList<>();
        List<String> keypoints = new ArrayList<>();
        List<String> quiz = new ArrayList<>();
        List<String> pitfalls = new ArrayList<>();
        for (Concept concept : normalizedConcepts) {
            String timestamps = timestamps(restored, concept.claim());
            outline.add(concept.topic() + timestamps);
            keypoints.add(concept.claim() + timestamps);
            quiz.add("问：" + concept.question() + " 答：" + concept.claim() + timestamps);
            pitfalls.add(concept.pitfall() + timestamps);
        }

        return new AnalysisResult(
                restored.title(),
                restored.conclusions(),
                restored.evidence(),
                restored.suggestions(),
                List.of(
                        new AnalysisResult.Section("outline", "知识点大纲", outline),
                        new AnalysisResult.Section("keypoints", "重点难点", keypoints),
                        new AnalysisResult.Section("quiz", "自测题", quiz),
                        new AnalysisResult.Section("pitfalls", "易错点", pitfalls)));
    }

    private static List<Concept> normalizeConcepts(List<Concept> concepts) {
        if (concepts == null || concepts.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个概念");
        }
        List<Concept> normalized = new ArrayList<>(concepts.size());
        Set<String> claims = new HashSet<>();
        for (Concept concept : concepts) {
            if (concept == null) throw new IllegalArgumentException("概念不能为空");
            String topic = requireCleanText(concept.topic(), "概念主题");
            String claim = requireCleanText(concept.claim(), "概念结论");
            String question = requireQuestionText(concept.question());
            String pitfall = requireCleanText(concept.pitfall(), "易错点");
            if (concept.evidenceIds() == null || concept.evidenceIds().isEmpty()) {
                throw new IllegalArgumentException("每个概念必须至少绑定一个证据 ID");
            }
            for (Integer id : concept.evidenceIds()) {
                if (id == null) throw new IllegalArgumentException("证据 ID 不能为空");
            }
            if (!claims.add(claim)) throw new IllegalArgumentException("结论不能重复: " + claim);
            normalized.add(new Concept(topic, claim, List.copyOf(concept.evidenceIds()), question, pitfall));
        }
        return normalized;
    }

    private static List<String> normalizeSuggestions(List<String> suggestions) {
        if (suggestions == null) throw new IllegalArgumentException("建议列表不能为空");
        List<String> normalized = new ArrayList<>(suggestions.size());
        for (String suggestion : suggestions) {
            normalized.add(requireCleanText(suggestion, "建议"));
        }
        return List.copyOf(normalized);
    }

    private static String requireCleanText(String value, String field) {
        if (value == null) throw new IllegalArgumentException(field + "不能为空");
        String cleaned = TRAILING_TIMESTAMPS.matcher(value.trim()).replaceFirst("");
        return requireText(cleaned, field);
    }

    private static String requireQuestionText(String value) {
        String cleaned = requireCleanText(value, "自测题");
        cleaned = QUESTION_PREFIX.matcher(cleaned).replaceFirst("");
        return requireText(cleaned, "自测题");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + "不能为空");
        return value.trim();
    }

    private static String timestamps(AnalysisResult result, String claim) {
        Set<String> unique = new LinkedHashSet<>();
        for (AnalysisResult.Evidence evidence : result.evidence()) {
            if (claim.equals(evidence.claim())) unique.add(EvidenceBinder.formatTime(evidence.timestampMs()));
        }
        StringBuilder suffix = new StringBuilder();
        unique.forEach(timestamp -> suffix.append(" [").append(timestamp).append(']'));
        return suffix.toString();
    }
}
