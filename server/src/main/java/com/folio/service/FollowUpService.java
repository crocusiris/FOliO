package com.folio.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisMode;
import com.folio.dto.TaskStage;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoEvidenceHit;
import com.folio.llm.LlmGateway;
import com.folio.utils.AnalysisTaskKeys;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 追问：在已有视频上下文上回答用户的后续问题。
 *
 * <p>快速路径：用追问原文做混合检索 → 把命中片段交给模型流式作答，要求每个论点标注 [mm:ss]
 * → 作答后核对引用的时间戳是否落在检索命中的片段里。
 * Function Calling 检索（{@link #retrieveEvidence}）供深度追问使用，首次分析仍走完整的
 * Planner / Executor / Critic 闭环（见 {@link AgentLoopService}）。
 */
@Service
public class FollowUpService {

    private static final Logger log = LoggerFactory.getLogger(FollowUpService.class);
    private static final String HISTORY_KEY_PREFIX = "followup:history:";
    private static final int HISTORY_MAX = 10;
    private static final Duration HISTORY_TTL = Duration.ofDays(7);
    private static final int MAX_EVIDENCE_HITS = 6;
    private static final int MAX_PREVIOUS_RESULT_CHARS = 3_000;
    /** 允许引用时间与命中片段边界有少量偏差：模型常把 02:05 写成 02:04。 */
    private static final long CITATION_TOLERANCE_MS = 2_000;
    private static final Pattern CITATION = Pattern.compile("\\[(\\d+):(\\d{2})(?::(\\d{2}))?]");

    private static final String ANSWER_SYSTEM_PROMPT = """
            你是 FOliO 的视频学习助教，当前职责是“追问作答”。
            事实只依据下方“本次召回的视频证据片段”，不使用视频以外的知识补全事实。
            已有分析和此前追问仅用于理解问题背景，绝不能作为事实、引用或原话来源；其中可混淆的时间标识已清除。
            每个事实论点后，只能复制对应当前片段逐条给出的起始时间标识，格式为 [mm:ss] 或 [h:mm:ss]，不得使用背景、结束时间或自行估算的时间。
            原话或直接引语只能逐字摘自当前片段的 ASR；OCR 只是画面文字，绝不能当作口述或说话者原话。
            当前证据不足时，明确说明本次召回证据的限制，不要用背景或臆测补足。
            用简洁的中文 Markdown 作答，不要输出 JSON，不要复述或改写题目。
            """;

    public interface Listener {
        default void onEvidence(List<VideoEvidenceHit> hits) { }

        default void onToken(String token) { }
    }

    public record Citation(String label, long timestampMs, boolean supported) { }

    public record Answer(String text, List<VideoEvidenceHit> evidence, List<Citation> citations, double supportRate) { }

    public record RetrievedEvidence(String summary, List<VideoEvidenceHit> hits) { }

    private final AgentCheckpointService checkpointService;
    private final LongVideoContextService longVideoContextService;
    private final AgentLoopService agentLoopService;
    private final LlmGateway llmGateway;
    private final AgentTelemetry telemetry;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public FollowUpService(AgentCheckpointService checkpointService,
                           LongVideoContextService longVideoContextService,
                           AgentLoopService agentLoopService,
                           LlmGateway llmGateway,
                           AgentTelemetry telemetry,
                           StringRedisTemplate redisTemplate,
                           ObjectMapper objectMapper) {
        this.checkpointService = checkpointService;
        this.longVideoContextService = longVideoContextService;
        this.agentLoopService = agentLoopService;
        this.llmGateway = llmGateway;
        this.telemetry = telemetry;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public Answer answer(Long mediaId, String originalGoal, String question, AnalysisMode mode, Listener listener) {
        AnalysisMode resolvedMode = mode == null ? AnalysisMode.GENERAL : mode;
        Listener sink = listener == null ? new Listener() { } : listener;
        VideoContext context = checkpointService.loadContext(mediaId);
        if (context == null) throw new VideoContextNotReadyException();

        String traceId = telemetry.start(mediaId, question, resolvedMode);
        telemetry.bind(traceId);
        try {
            return agentLoopService.executeWithinBudget(() -> {
                AgentState previous = originalGoal == null
                        ? null : checkpointService.loadResult(mediaId, originalGoal, resolvedMode);
                String historyKey = historyKey(mediaId, originalGoal, resolvedMode);
                List<String> history = loadHistory(historyKey, mediaId);

                // 快速路径直接用追问原文做一次混合检索。Function Calling 每次调用工具都会再触发一次
                // 检索规划，实测首字要等约 60 秒，只留给不追求速度的深度追问。
                long retrievalStarted = System.nanoTime();
                List<VideoEvidenceHit> hits = directSearch(mediaId, context, question);
                telemetry.stage(traceId, TaskStage.RETRIEVAL.name(), retrievalStarted, true);
                sink.onEvidence(hits);

                String text = llmGateway.streamChat("FOLLOW_UP_ANSWER", ANSWER_SYSTEM_PROMPT,
                        answerPrompt(originalGoal, previous, history, hits, question), sink::onToken);
                List<Citation> citations = checkCitations(text, hits);
                long supported = citations.stream().filter(Citation::supported).count();
                double supportRate = citations.isEmpty() ? 0 : (double) supported / citations.size();
                telemetry.increment(traceId, "followUpCitations", citations.size());
                telemetry.increment(traceId, "followUpSupportedCitations", supported);
                saveHistory(historyKey, mediaId, question, text);
                return new Answer(text, hits, citations, supportRate);
            });
        } finally {
            telemetry.flush(traceId);
            telemetry.clear();
        }
    }

    /**
     * 轻量 Function Calling：模型通过 searchEvidence 工具自行决定检索词，可多次调用。
     * 返回模型对证据的摘要和所有命中片段；任何异常都不阻断追问主流程。
     */
    public RetrievedEvidence retrieveEvidence(Long mediaId, VideoContext context, String question) {
        Map<Long, VideoEvidenceHit> collected = new LinkedHashMap<>();
        try {
            ToolSpecification searchTool = ToolSpecification.builder()
                    .name("searchEvidence")
                    .description("在视频的时间轴证据中检索与问题相关的片段，返回时间戳、语音文字和 OCR 文本。")
                    .parameters(JsonObjectSchema.builder()
                            .addStringProperty("query", "检索关键词或问题描述")
                            .required("query")
                            .build())
                    .build();
            String summary = llmGateway.chatWithTools(
                    "FOLLOW_UP_RETRIEVAL",
                    """
                    你是视频证据检索助手。根据用户的追问，调用 searchEvidence 工具检索相关视频证据。
                    如果一次检索不够，可以多次调用。最后用简短中文总结检索到的证据要点。
                    """,
                    "当前追问：" + question,
                    List.of(searchTool),
                    arguments -> {
                        String query = extractQuery(arguments);
                        List<VideoEvidenceHit> hits = longVideoContextService.searchEvidence(
                                mediaId, new VideoContext(context.source(), query, context.segments()));
                        hits.forEach(hit -> collected.putIfAbsent(hit.startMs(), hit));
                        return formatHits(hits);
                    },
                    3);
            return new RetrievedEvidence(summary, topHits(collected));
        } catch (AgentExecutionBudget.DeadlineExceededException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Function Calling 检索证据失败，跳过增强检索 mediaId={}", mediaId, e);
            return new RetrievedEvidence("", topHits(collected));
        }
    }

    public String historyKey(Long mediaId, String originalGoal, AnalysisMode mode) {
        String scopedGoal = originalGoal == null || originalGoal.isBlank()
                ? "__FOLLOW_UP_WITHOUT_ORIGINAL_GOAL__"
                : originalGoal;
        return HISTORY_KEY_PREFIX + mediaId + ":" + AnalysisTaskKeys.goalDigest(scopedGoal, mode);
    }

    public List<String> loadHistory(String key, Long mediaId) {
        try {
            List<String> history = redisTemplate.opsForList().range(key, 0, HISTORY_MAX - 1);
            return history == null ? List.of() : history;
        } catch (Exception e) {
            log.warn("读取追问历史失败 mediaId={}", mediaId, e);
            return List.of();
        }
    }

    public void saveHistory(String key, Long mediaId, String question, String answer) {
        try {
            redisTemplate.opsForList().rightPush(key, "问：" + question + "\n答：" + answer);
            redisTemplate.opsForList().trim(key, -HISTORY_MAX, -1);
            redisTemplate.expire(key, HISTORY_TTL);
        } catch (Exception e) {
            log.warn("保存追问历史失败 mediaId={}", mediaId, e);
        }
    }

    static List<Citation> checkCitations(String text, List<VideoEvidenceHit> hits) {
        Map<String, Citation> citations = new LinkedHashMap<>();
        Matcher matcher = CITATION.matcher(text == null ? "" : text);
        while (matcher.find()) {
            long first = Long.parseLong(matcher.group(1));
            long second = Long.parseLong(matcher.group(2));
            long seconds = matcher.group(3) == null
                    ? first * 60 + second
                    : first * 3600 + second * 60 + Long.parseLong(matcher.group(3));
            if (second >= 60 || (matcher.group(3) != null && Long.parseLong(matcher.group(3)) >= 60)) continue;
            long timestampMs = seconds * 1000;
            boolean supported = hits.stream().anyMatch(hit ->
                    timestampMs >= hit.startMs() - CITATION_TOLERANCE_MS
                            && timestampMs <= hit.endMs() + CITATION_TOLERANCE_MS);
            citations.putIfAbsent(matcher.group(), new Citation(matcher.group(), timestampMs, supported));
        }
        return List.copyOf(citations.values());
    }

    private List<VideoEvidenceHit> directSearch(Long mediaId, VideoContext context, String question) {
        try {
            return topHits(longVideoContextService.searchEvidence(
                    mediaId, new VideoContext(context.source(), question, context.segments())));
        } catch (AgentExecutionBudget.DeadlineExceededException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("追问直接检索失败 mediaId={}", mediaId, e);
            return List.of();
        }
    }

    private List<VideoEvidenceHit> topHits(Map<Long, VideoEvidenceHit> collected) {
        return topHits(new ArrayList<>(collected.values()));
    }

    private List<VideoEvidenceHit> topHits(List<VideoEvidenceHit> hits) {
        return hits == null ? List.of() : List.copyOf(hits.subList(0, Math.min(MAX_EVIDENCE_HITS, hits.size())));
    }

    static String answerPrompt(String originalGoal,
                               AgentState previous,
                               List<String> history,
                               List<VideoEvidenceHit> hits,
                               String question) {
        StringBuilder prompt = new StringBuilder();
        if (originalGoal != null && !originalGoal.isBlank()) prompt.append("原始学习目标：").append(originalGoal).append("\n\n");
        if (previous != null && previous.result() != null) {
            String previousResult = previous.result().toMarkdown();
            if (previousResult.length() > MAX_PREVIOUS_RESULT_CHARS) {
                previousResult = previousResult.substring(0, MAX_PREVIOUS_RESULT_CHARS);
            }
            prompt.append("已有分析（仅供理解问题背景，禁止作为事实、引用或原话来源）：\n")
                    .append(withoutTimestamps(previousResult)).append("\n\n");
        }
        if (!history.isEmpty()) {
            prompt.append("此前追问（仅供理解问题背景，禁止作为事实、引用或原话来源）：\n");
            history.forEach(item -> prompt.append(withoutTimestamps(item)).append("\n"));
            prompt.append("\n");
        }
        prompt.append("本次召回的视频证据片段（唯一事实、引用与原话来源）：\n");
        if (hits.isEmpty()) prompt.append("（没有检索到相关片段，请说明当前证据限制）\n");
        int index = 1;
        for (VideoEvidenceHit hit : hits) {
            prompt.append("片段 ").append(index++).append("，起始时间标识：[").append(clock(hit.startMs()))
                    .append("]，结束时间：").append(clock(hit.endMs())).append("\n");
            if (!hit.transcript().isBlank()) prompt.append("当前 ASR 原话：").append(hit.transcript()).append("\n");
            if (!hit.ocrTexts().isEmpty()) {
                prompt.append("OCR 画面文字（非口述，不可作为原话引用）：")
                        .append(String.join(" ", hit.ocrTexts())).append("\n");
            }
        }
        prompt.append("\n学生的原始追问：").append(question);
        return prompt.toString();
    }

    private static String withoutTimestamps(String text) {
        return CITATION.matcher(text).replaceAll("");
    }

    private String extractQuery(String arguments) {
        try {
            JsonNode query = objectMapper.readTree(arguments).get("query");
            return query == null ? "" : query.asText();
        } catch (Exception e) {
            log.warn("解析 searchEvidence 参数失败: {}", arguments, e);
            return "";
        }
    }

    private String formatHits(List<VideoEvidenceHit> hits) {
        if (hits == null || hits.isEmpty()) return "未检索到相关证据";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(hits.size(), 5); i++) {
            VideoEvidenceHit hit = hits.get(i);
            sb.append(i + 1).append(". [").append(clock(hit.startMs())).append(" - ").append(clock(hit.endMs()))
                    .append("] ").append(hit.snippet()).append("\n");
            if (!hit.transcript().isBlank()) sb.append("语音：").append(hit.transcript()).append("\n");
            if (!hit.ocrTexts().isEmpty()) sb.append("OCR：").append(String.join(" ", hit.ocrTexts())).append("\n");
        }
        return sb.toString();
    }

    static String clock(long timestampMs) {
        long seconds = Math.max(0, timestampMs / 1000);
        long hours = seconds / 3600;
        String minuteSecond = String.format("%02d:%02d", (seconds % 3600) / 60, seconds % 60);
        return hours > 0 ? hours + ":" + minuteSecond : minuteSecond;
    }
}
