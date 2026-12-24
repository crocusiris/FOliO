package com.folio.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class EvidenceBinder {

    private static final Pattern NON_CONTENT = Pattern.compile("[\\p{P}\\p{S}\\s]+");

    private final List<Entry> entries;
    private final Map<Integer, Entry> entriesById;

    private EvidenceBinder(List<Entry> entries) {
        this.entries = List.copyOf(entries);
        this.entriesById = new HashMap<>();
        entries.forEach(entry -> entriesById.put(entry.id(), entry));
    }

    static EvidenceBinder from(VideoContext context) {
        return fromSegments(context.segments());
    }

    static EvidenceBinder fromSegments(List<VideoContext.VideoSegment> segments) {
        List<Entry> entries = new ArrayList<>();
        if (segments == null) return new EvidenceBinder(entries);
        int nextId = 1;
        for (VideoContext.VideoSegment segment : segments) {
            if (segment == null || segment.endMs() <= segment.startMs()) continue;
            String time = "[" + formatTime(segment.startMs()) + "]";
            if (hasVerifiableText(segment.transcript())) {
                entries.add(new Entry(
                        nextId++, segment.startMs(), segment.endMs(), time, "ASR", segment.transcript().trim()));
            }
            if (segment.ocrTexts() != null) {
                for (String text : segment.ocrTexts()) {
                    if (hasVerifiableText(text)) {
                        entries.add(new Entry(
                                nextId++, segment.startMs(), segment.endMs(), time, "OCR", text.trim()));
                    }
                }
            }
        }
        return new EvidenceBinder(entries);
    }

    static boolean hasVerifiableText(String value) {
        return value != null && !NON_CONTENT.matcher(value).replaceAll("").isEmpty();
    }

    static String formatTime(long timestampMs) {
        long seconds = Math.max(0L, timestampMs) / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    List<Entry> entries() {
        return entries;
    }

    String toJson(ObjectMapper objectMapper) throws Exception {
        return objectMapper.writeValueAsString(entries);
    }

    AnalysisResult restore(Draft draft) {
        if (draft == null) throw new IllegalArgumentException("Executor 产物不能为空");
        List<String> conclusions = draft.conclusions() == null ? List.of() : draft.conclusions();
        if (conclusions.isEmpty() || conclusions.stream().anyMatch(c -> c == null || c.isBlank())) {
            throw new IllegalArgumentException("结论不能为空");
        }
        List<Binding> bindings = draft.evidence() == null ? List.of() : draft.evidence();
        Set<String> boundClaims = new HashSet<>();
        List<AnalysisResult.Evidence> evidence = new ArrayList<>();

        for (Binding binding : bindings) {
            if (binding == null || binding.claim() == null || !conclusions.contains(binding.claim())) {
                throw new IllegalArgumentException("证据必须绑定 conclusions 中的原结论");
            }
            if (binding.evidenceIds() == null || binding.evidenceIds().isEmpty()) {
                throw new IllegalArgumentException("每条结论的证据 ID 列表不能为空");
            }
            boundClaims.add(binding.claim());
            Set<Integer> uniqueIds = new LinkedHashSet<>();
            for (Integer id : binding.evidenceIds()) {
                if (id == null) throw new IllegalArgumentException("证据 ID 不能为空");
                if (!uniqueIds.add(id)) continue;
                Entry entry = entriesById.get(id);
                if (entry == null) throw new IllegalArgumentException("证据 ID 越界: " + id);
                evidence.add(new AnalysisResult.Evidence(
                        entry.startMs(), entry.source(), entry.content(), binding.claim()));
            }
        }

        Set<String> requiredClaims = new HashSet<>(conclusions);
        if (!boundClaims.equals(requiredClaims)) {
            throw new IllegalArgumentException("每条结论都必须至少绑定一个证据 ID");
        }
        return new AnalysisResult(
                draft.title(), conclusions, evidence, draft.suggestions(), draft.sections());
    }

    record Entry(int id, long startMs, long endMs, String time, String source, String content) { }

    record Draft(
            String title,
            List<String> conclusions,
            List<Binding> evidence,
            List<String> suggestions,
            List<AnalysisResult.Section> sections
    ) { }

    record Binding(String claim, List<Integer> evidenceIds) { }
}
