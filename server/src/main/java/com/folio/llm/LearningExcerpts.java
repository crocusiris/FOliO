package com.folio.llm;

import com.folio.dto.AnalysisResult;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Each study answer must reference one sentence from an immutable source segment. */
final class LearningExcerpts {
    private static final Pattern BREAK = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+|\\R+");
    // A timed ASR window often starts mid-sentence. Favor self-contained statements
    // when the recording has enough material, without discarding a short clip or OCR-only lesson.
    private static final Pattern FRAGMENT = Pattern.compile(
            "^(?:的|了|着|而|嗯|哦|啊|那么|比如|举个|也就是|所以|它|他|她|这[个种些就里]|我[们要]|你[看们])"
            + "|(?:在于|就是|比如|例如|以及|包括|还有|从这些|等等)[。！？.!?]?$");
    private final EvidenceBinder binder;
    private final List<Sentence> sentences;

    LearningExcerpts(EvidenceBinder binder) {
        this.binder = binder;
        List<Sentence> rawSentences = new ArrayList<>();
        for (var entry : binder.entries()) {
            for (String raw : BREAK.split(entry.content())) {
                String text = raw.strip();
                if (!EvidenceBinder.hasVerifiableText(text)) continue;
                rawSentences.add(new Sentence(rawSentences.size() + 1, entry.id(), entry.time(), entry.source(), text));
            }
        }
        var complete = rawSentences.stream()
                .filter(s -> s.text().length() >= 14 && s.text().length() <= 90)
                .filter(s -> !FRAGMENT.matcher(s.text()).find())
                .filter(s -> s.text().endsWith("。") || s.text().endsWith("."))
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
        if (selection == null || selection.concepts() == null || selection.concepts().isEmpty()
                || selection.concepts().size() < Math.min(3, candidates.size())
                || selection.concepts().size() > 5) {
            throw new IllegalArgumentException("学习笔记需要 3 至 5 个知识点，候选不足时按实际数量填写");
        }
        List<LearningDraft.Concept> concepts = new ArrayList<>();
        var used = new java.util.HashSet<Integer>();
        for (Choice choice : selection.concepts()) {
            if (choice == null || choice.sentenceId() < 1 || choice.sentenceId() > sentences.size()) {
                throw new IllegalArgumentException("引用的原句不存在");
            }
            Sentence source = sentences.get(choice.sentenceId() - 1);
            if (!candidates.contains(source)) throw new IllegalArgumentException("引用超出本轮候选原句");
            if (choice.answer() == null || choice.answer().isBlank()) {
                throw new IllegalArgumentException("学习笔记缺少自测答案");
            }
            if (!used.add(choice.sentenceId())) throw new IllegalArgumentException("同一原句不可重复使用");
            if (choice.misreading() == null || choice.misreading().isBlank()) {
                throw new IllegalArgumentException("学习笔记缺少易错点");
            }
            // Reuse the same supported statement in the correction, quiz and key points.
            String correction = "误读：“" + choice.misreading().strip() + "”　纠正：" + choice.answer().strip();
            concepts.add(new LearningDraft.Concept(choice.topic(), choice.answer(),
                    List.of(source.entryId()), choice.question(), correction));
        }
        return new LearningDraft(selection.title(), concepts, selection.suggestions()).restore(binder);
    }

    record Sentence(int sentenceId, @com.fasterxml.jackson.annotation.JsonIgnore int entryId,
                    String time, String source, String text) { }
    record Shortlist(List<Integer> sentenceIds) { }
    record Selection(String title, List<Choice> concepts, List<String> suggestions) { }
    record Choice(int sentenceId, String topic, String question, String answer, String misreading) { }
}
