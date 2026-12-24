package com.folio.llm;

import com.folio.dto.AnalysisResult;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Each study answer must reference one sentence from an immutable source segment. */
final class LearningExcerpts {
    private static final Pattern BREAK = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+|\\R+");
    private final EvidenceBinder binder;
    private final List<Sentence> sentences = new ArrayList<>();

    LearningExcerpts(EvidenceBinder binder) {
        this.binder = binder;
        for (var entry : binder.entries()) {
            for (String raw : BREAK.split(entry.content())) {
                String text = raw.strip();
                if (!EvidenceBinder.hasVerifiableText(text)) continue;
                sentences.add(new Sentence(sentences.size() + 1, entry.id(), entry.time(), entry.source(), text));
            }
        }
    }

    List<Sentence> sentences() {
        return List.copyOf(sentences);
    }

    AnalysisResult restore(Selection selection) {
        if (selection == null || selection.concepts() == null || selection.concepts().isEmpty()
                || selection.concepts().size() > 7) {
            throw new IllegalArgumentException("学习笔记需要 1 至 7 个知识点");
        }
        List<LearningDraft.Concept> concepts = new ArrayList<>();
        for (Choice choice : selection.concepts()) {
            if (choice == null || choice.sentenceId() < 1 || choice.sentenceId() > sentences.size()) {
                throw new IllegalArgumentException("引用的原句不存在");
            }
            Sentence source = sentences.get(choice.sentenceId() - 1);
            if (choice.answer() == null || choice.answer().isBlank()) {
                throw new IllegalArgumentException("学习笔记缺少自测答案");
            }
            concepts.add(new LearningDraft.Concept(choice.topic(), choice.answer(),
                    List.of(source.entryId()), choice.question(), choice.pitfall()));
        }
        return new LearningDraft(selection.title(), concepts, selection.suggestions()).restore(binder);
    }

    record Sentence(int sentenceId, @com.fasterxml.jackson.annotation.JsonIgnore int entryId,
                    String time, String source, String text) { }
    record Selection(String title, List<Choice> concepts, List<String> suggestions) { }
    record Choice(int sentenceId, String topic, String question, String answer, String pitfall) { }
}
