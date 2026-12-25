package com.folio.llm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.folio.dto.AnalysisResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Each study answer must reference one sentence from an immutable source segment. */
final class LearningExcerpts {
    private static final Pattern BREAK = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+|\\R+");
    // A timed ASR window often starts mid-sentence. Favor self-contained statements
    // when the recording has enough material, without discarding a short clip or OCR-only lesson.
    private static final Pattern FRAGMENT = Pattern.compile(
            "^(?:的|了|着|而|嗯|哦|啊|那么(?![，,])|比如|举个|也就是|所以(?![，,])|它|他|她|这[个种些就里]|我[们要]|你[看们])"
            + "|(?:在于|就是|比如|例如|以及|包括|还有|从这些|等等)[。！？.!?]?$");
    private static final Pattern DANGLING_LEAD = Pattern.compile("^([^\\p{P}\\p{S}\\s]{1,4})[，,]");
    private static final Set<String> ALLOWED_LEAD_PREFIXES = Set.of(
            "所以", "但是", "但", "因此", "然后", "如果", "比如", "例如", "那么", "同时",
            "另外", "首先", "其次", "最后", "而且", "不过", "当然", "现在", "其实",
            "接下来", "前面", "后面", "这里", "也就是说", "换句话说");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{3,}");
    private static final Pattern TIMESTAMP_MARKER = Pattern.compile("\\s*\\[\\d+:\\d+\\]");
    private static final Pattern QUESTION_PREFIX = Pattern.compile("^(?:问[:：]|Q[:：])\\s*", Pattern.CASE_INSENSITIVE);
    private final EvidenceBinder binder;
    private final List<Sentence> sentences;

    LearningExcerpts(EvidenceBinder binder) {
        this.binder = binder;
        List<Sentence> rawSentences = new ArrayList<>();
        List<Sentence> candidatesForComplete = new ArrayList<>();
        for (var entry : binder.entries()) {
            List<String> parts = new ArrayList<>();
            for (String raw : BREAK.split(entry.content())) {
                String text = raw.strip();
                if (EvidenceBinder.hasVerifiableText(text)) parts.add(text);
            }
            for (String text : parts) {
                rawSentences.add(new Sentence(rawSentences.size() + 1, entry.id(), entry.time(), entry.source(), text));
            }
            int from = "ASR".equals(entry.source()) && parts.size() >= 2 ? 1 : 0;
            for (String text : parts.subList(from, parts.size())) {
                candidatesForComplete.add(new Sentence(0, entry.id(), entry.time(), entry.source(), text));
            }
        }
        var complete = candidatesForComplete.stream()
                .filter(s -> EvidenceBinder.hasVerifiableText(s.text()))
                .filter(s -> s.text().length() >= 14 && s.text().length() <= 90)
                .filter(s -> !MULTI_SPACE.matcher(s.text()).find())
                .filter(s -> !FRAGMENT.matcher(s.text()).find())
                .filter(s -> s.text().endsWith("。") || s.text().endsWith("."))
                .filter(s -> {
                    var matcher = DANGLING_LEAD.matcher(s.text());
                    return !matcher.find() || ALLOWED_LEAD_PREFIXES.contains(matcher.group(1));
                })
                .toList();
        // Only the prompt ID changes. Keep the original segment identity for source lookup.
        var available = complete.size() >= 10 ? complete : rawSentences;
        List<Sentence> indexed = new ArrayList<>(available.size());
        for (Sentence original : available) {
            indexed.add(new Sentence(indexed.size() + 1, original.entryId(), original.time(),
                    original.source(), original.text()));
        }
        sentences = List.copyOf(indexed);
    }

    List<Sentence> sentences() {
        return sentences;
    }

    List<Sentence> shortlist(Shortlist pick) {
        if (pick == null || pick.sentenceIds() == null || pick.sentenceIds().isEmpty()) {
            throw new IllegalArgumentException("未选择学习原句");
        }
        List<Sentence> chosen = new ArrayList<>();
        for (Integer id : pick.sentenceIds()) {
            if (id == null || id < 1 || id > sentences.size()) {
                throw new IllegalArgumentException("引用的原句不存在");
            }
            var item = sentences.get(id - 1);
            if (!chosen.contains(item)) chosen.add(item);
        }
        if (chosen.size() > 16) {
            // Spread an overlong selection across the lesson instead of taking only the opening.
            List<Sentence> spaced = new ArrayList<>(16);
            for (int i = 0; i < 16; i++) spaced.add(chosen.get(i * (chosen.size() - 1) / 15));
            return List.copyOf(spaced);
        }
        return List.copyOf(chosen);
    }

    AnalysisResult restore(Selection selection, List<Sentence> candidates) {
        int minConcepts = candidates == null ? 1 : Math.max(1, Math.min(3,
                (int) candidates.stream().map(Sentence::time).distinct().count()));
        if (candidates == null || candidates.isEmpty()) {
            throw new IllegalArgumentException("候选原句不能为空");
        }
        if (selection == null || selection.concepts() == null || selection.concepts().isEmpty()
                || selection.concepts().size() < minConcepts
                || selection.concepts().size() > 5) {
            throw new IllegalArgumentException("学习笔记需要 3 至 5 个知识点，候选不足时按实际数量填写");
        }
        List<LearningDraft.Concept> concepts = new ArrayList<>();
        var usedSentences = new HashSet<Integer>();
        var usedWindows = new HashSet<String>();
        for (Choice choice : selection.concepts()) {
            if (choice == null || choice.sentenceId() < 1 || choice.sentenceId() > sentences.size()) {
                throw new IllegalArgumentException("引用的原句不存在");
            }
            Sentence source = sentences.get(choice.sentenceId() - 1);
            if (!candidates.contains(source)) throw new IllegalArgumentException("引用超出本轮候选原句");
            if (!usedSentences.add(choice.sentenceId())) throw new IllegalArgumentException("同一原句不可重复使用");
            if (!usedWindows.add(source.time())) throw new IllegalArgumentException("同一证据窗口不可重复使用");
            String topic = cleanField(choice.topic(), "知识点主题");
            String question = cleanField(choice.question(), "自测问题");
            question = QUESTION_PREFIX.matcher(question).replaceFirst("").strip();
            if (question.isEmpty()) throw new IllegalArgumentException("自测问题不能为空");
            String misreading = cleanField(choice.misreading(), "易错点");
            String claim = source.text().strip();
            // Reuse the verbatim source sentence in the correction, quiz and key points.
            String correction = "误读：“" + misreading + "”　纠正：" + claim;
            concepts.add(new LearningDraft.Concept(topic, claim,
                    List.of(source.entryId()), question, correction));
        }
        return new LearningDraft(selection.title(), concepts, selection.suggestions()).restore(binder);
    }

    private static String cleanField(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + "不能为空");
        String cleaned = TIMESTAMP_MARKER.matcher(value).replaceAll("").strip();
        if (cleaned.isEmpty()) throw new IllegalArgumentException(field + "不能为空");
        return cleaned;
    }

    record Sentence(int sentenceId, @com.fasterxml.jackson.annotation.JsonIgnore int entryId,
                    String time, String source, String text) { }
    record Shortlist(List<Integer> sentenceIds) { }
    record Selection(String title, List<Choice> concepts, List<String> suggestions) { }
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Choice(int sentenceId, String topic, String question, String misreading) { }
}
