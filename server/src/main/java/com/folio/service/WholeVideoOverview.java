package com.folio.service;

import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoContext.VideoSegment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 全片概览按时间段分配原文预算。摘要和关键词只负责选材，不能作为引用。 */
final class WholeVideoOverview {
    private static final String FULL_SCOPE = "(?:全片|全程|全视频|整(?:个|段|部|门|场|节)?(?:视频|课程|课(?!程)|会议|讲座|录像)"
            + "|(?:按|逐|各|每个?|每一|所有|全部)(?:章节?|段落?)|全部内容|所有知识点)";
    private static final String OUTPUT = "(?:学习笔记|会议纪要|操作手册|知识点大纲|结构化分析报告)";
    // “针对整门课程”“只要摘要”限定的是整体范围或输出格式。具体章节、时间和其他主题限制仍优先。
    private static final Pattern FOCUSED = Pattern.compile(
            "当前追问：|(?:只(?:讲|要|看|分析|总结|关注|提取)|仅(?:限|看|分析|总结|关注)|针对|关于|聚焦)"
            + "(?!\\s*(?:" + FULL_SCOPE + "(?!中|里)|(?:摘要|" + OUTPUT + ")(?=$|[\\s，。！？,!.?])))"
            + "|第[一二三四五六七八九十百零〇两\\d]+[章节段讲]|\\d{1,3}[:：]\\d{2}"
            + "|(?:开头|结尾|前|后)\\s*[一二三四五六七八九十两\\d]+分|\\b(?:only|specifically|chapter \\d+)\\b");
    private static final Pattern OVERVIEW = Pattern.compile(
            FULL_SCOPE + "|分(?:章节?|段)(?:梳理|概括|总结|提炼)"
            + "|(?:视频|课程|会议|本课)(?:的)?(?:核心内容|主要内容|要点|大纲|摘要|讲了什么)"
            + "|按时间(?:顺序|线)|" + OUTPUT
            + "|(?:总结|概括|梳理|归纳|提炼)(?:一下)?(?:这[个段节门场]?|本)?(?:长?视频|课程|课(?!程)|会议|内容|要点|重点|知识点|主要内容)(?!中|里)"
            + "|^(?:总结|概括|(?:只要)?摘要|做笔记|提炼要点)$"
            + "|\\b(?:overview|summary|summari[sz]e|chapter by chapter|all chapters|meeting minutes|study notes)\\b");
    private static final String SECTION_KEY = "timelineOverview";

    private WholeVideoOverview() { }

    static boolean requested(VideoContext context) {
        String goal = context.userGoal().toLowerCase(Locale.ROOT);
        return !FOCUSED.matcher(goal).find() && OVERVIEW.matcher(goal).find()
                && context.segments().stream().anyMatch(s -> s.startMs() >= VideoChunkingService.CHUNK_MS);
    }

    record Selection(List<VideoSegment> segments, int availableChunks, int selectedChunks) { }

    static Selection select(List<VideoChunk> chunks, int budget,
                            List<Long> requiredTimes, List<VideoSegment> matches) {
        Map<VideoSegment, Integer> matched = new HashMap<>();
        for (int i = 0; i < matches.size(); i++) matched.putIfAbsent(matches.get(i), i);
        List<List<VideoSegment>> groups = new ArrayList<>();
        for (VideoChunk chunk : chunks) {
            AgentExecutionBudget.check("全片分段选材");
            List<VideoSegment> group = chunk.rawSegments().stream()
                    .filter(s -> usable(s.transcript()) || s.ocrTexts().stream().anyMatch(WholeVideoOverview::usable))
                    .map(s -> new Ranked(s, requiredTimes.stream().anyMatch(t -> s.startMs() <= t && t < s.endMs()),
                            matched.getOrDefault(s, Integer.MAX_VALUE), relevance(s, chunk)))
                    .sorted(Comparator.comparing(Ranked::required).reversed()
                            .thenComparingInt(Ranked::retryPosition)
                            .thenComparing(Comparator.comparingInt(Ranked::score).reversed()))
                    .map(Ranked::segment)
                    .toList();
            if (!group.isEmpty()) groups.add(group);
        }

        // 先给每段一个名额，再轮流补充。避免片头或单页超长 OCR 用掉后面章节的预算。
        // 先满足较小的原文请求，剩余预算由长片段平分。总量能放下时不截断任何片段。
        groups.sort(Comparator.comparingInt(group -> length(group.getFirst())));
        List<VideoSegment> selected = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            int quota = budget / (groups.size() - i);
            VideoSegment first = limit(groups.get(i).getFirst(), quota);
            if (length(first) == 0) continue;
            selected.add(first);
            budget -= length(first);
        }
        int covered = selected.size();
        int maxSize = groups.stream().mapToInt(List::size).max().orElse(0);
        for (int rank = 1; rank < maxSize && budget > 0; rank++) {
            for (List<VideoSegment> group : groups) {
                if (rank >= group.size()) continue;
                VideoSegment segment = group.get(rank);
                int chars = length(segment);
                if (chars > budget) continue;
                selected.add(segment);
                budget -= chars;
            }
        }
        selected.sort(Comparator.comparingLong(VideoSegment::startMs));
        return new Selection(List.copyOf(selected), groups.size(), covered);
    }

    private record Ranked(VideoSegment segment, boolean required, int retryPosition, int score) { }

    private static int relevance(VideoSegment segment, VideoChunk chunk) {
        String text = segment.transcript() + "\n" + String.join("\n", segment.ocrTexts());
        long keywords = chunk.keywords().stream().filter(word -> !word.isBlank() && text.contains(word))
                .limit(10).count();
        int score = (int) keywords * 100 + Math.min(80, text.length());
        if (!chunk.segmentSummary().isBlank() && text.contains(chunk.segmentSummary())) score += 100;
        return score;
    }

    static int length(VideoSegment segment) {
        return segment.transcript().length() + segment.ocrTexts().stream().mapToInt(String::length).sum();
    }

    /** 保留时间戳，仅截取原文中的连续子串，防止一句特别长时突破预算。 */
    static VideoSegment limit(VideoSegment segment, int chars) {
        if (length(segment) <= chars) return segment;
        List<String> ocr = new ArrayList<>();
        int speechLimit = segment.ocrTexts().isEmpty() ? chars : Math.max(chars / 2, chars -
                segment.ocrTexts().stream().mapToInt(String::length).sum());
        String transcript = prefix(segment.transcript(), speechLimit);
        int remaining = chars - transcript.length();
        for (String text : segment.ocrTexts()) {
            if (remaining <= 0) break;
            String clipped = prefix(text, remaining);
            if (!clipped.isBlank()) ocr.add(clipped);
            remaining -= clipped.length();
        }
        return new VideoSegment(segment.startMs(), segment.endMs(), transcript, ocr, segment.evidenceFrames());
    }

    private static String prefix(String text, int chars) {
        if (text.length() <= chars) return text;
        int end = chars;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    private static boolean usable(String text) {
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    /** 学习模式只精选 3 至 5 个原理。另附逐段可定位的原文，避免把未选中的章节从报告中抹掉。 */
    static AnalysisResult withRecap(VideoContext context, AnalysisResult result) {
        if (result == null || !requested(context)) return result;
        var groups = context.segments().stream().collect(Collectors.groupingBy(
                s -> s.startMs() / VideoChunkingService.CHUNK_MS, LinkedHashMap::new, Collectors.toList()));
        if (groups.size() < 2) return result;
        List<String> items = new ArrayList<>();
        Set<Excerpt> cited = result.evidence().stream()
                .map(e -> new Excerpt(e.timestampMs(), e.source(), e.content()))
                .collect(Collectors.toSet());
        for (List<VideoSegment> group : groups.values()) {
            List<Excerpt> sources = new ArrayList<>();
            for (VideoSegment segment : group) {
                sources.add(new Excerpt(segment.startMs(), "ASR", segment.transcript()));
                segment.ocrTexts().forEach(text -> sources.add(new Excerpt(segment.startMs(), "OCR", text)));
            }
            // 同一时间可能既有 OCR 又有 ASR，仅优先选取实际被引用的那一路。
            sources.stream().filter(source -> usable(source.text()))
                    .max(Comparator.comparing((Excerpt source) -> cited.contains(source))
                            .thenComparingInt(source -> Math.min(source.text().length(), 120)))
                    .map(Excerpt::markdown)
                    .ifPresent(items::add);
        }
        if (items.isEmpty()) return result;
        List<AnalysisResult.Section> sections = new ArrayList<>();
        sections.add(new AnalysisResult.Section(SECTION_KEY, "分段回顾（原文摘录）", items));
        result.sections().stream().filter(s -> !SECTION_KEY.equals(s.key())).forEach(sections::add);
        return new AnalysisResult(result.title(), result.conclusions(), result.evidence(), result.suggestions(), sections);
    }

    private record Excerpt(long timestampMs, String source, String text) {
        String markdown() {
            long seconds = timestampMs / 1000;
            String excerpt = prefix(text, 120).replaceAll("\\s+", " ").strip()
                    .replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]").replace("<", "&lt;");
            if (text.length() > 120) excerpt += "…";
            return String.format(Locale.ROOT, "[%02d:%02d] %s「%s」", seconds / 60, seconds % 60,
                    "ASR".equals(source) ? "语音" : "画面", excerpt);
        }
    }
}
