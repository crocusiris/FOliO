package com.folio.service;

import com.folio.dto.AnalysisMode;
import com.folio.utils.AnalysisTaskKeys;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

@Service
public class AgentTelemetry {

    private static final Logger log = LoggerFactory.getLogger(AgentTelemetry.class);
    private static final int MAX_TRACES = 500;
    private static final Duration TRACE_TTL = Duration.ofDays(7);

    private final Map<String, TraceData> traces = new ConcurrentHashMap<>();
    private final Map<String, String> latestTraceByTask = new ConcurrentHashMap<>();
    private final ThreadLocal<String> currentTrace = new ThreadLocal<>();
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final FolioMetrics metrics;

    public AgentTelemetry(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, FolioMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    public String start(Long taskId, String goal) {
        return start(taskId, goal, AnalysisMode.GENERAL);
    }

    public String start(Long taskId, String goal, AnalysisMode mode) {
        String goalDigest = AnalysisTaskKeys.goalDigest(goal, mode);
        String taskKey = taskKey(taskId, goalDigest);
        if (traces.size() >= MAX_TRACES) {
            traces.values().stream()
                    .min(Comparator.comparing(trace -> trace.startedAt))
                    .ifPresent(trace -> {
                        traces.remove(trace.traceId);
                        latestTraceByTask.remove(trace.taskKey, trace.traceId);
                    });
        }
        String traceId = UUID.randomUUID().toString();
        traces.put(traceId, new TraceData(traceId, taskId, goalDigest, taskKey));
        latestTraceByTask.put(taskKey, traceId);
        currentTrace.set(traceId);
        persist(traces.get(traceId));
        log.info("agent_trace traceId={} taskId={} stage=START status=SUCCESS", traceId, taskId);
        return traceId;
    }

    public void bind(String traceId) {
        currentTrace.set(traceId);
    }

    public void clear() {
        currentTrace.remove();
    }

    String currentTraceId() {
        return currentTrace.get();
    }

    public void flush(String traceId) {
        TraceData trace = traces.get(traceId);
        if (trace != null) persist(trace);
    }

    public void stage(String traceId, String stage, long startedNanos, boolean success) {
        TraceData trace = traces.get(traceId);
        if (trace == null) return;
        long durationMs = (System.nanoTime() - startedNanos) / 1_000_000;
        trace.stageDurations.merge(stage, durationMs, Long::sum);
        trace.increment(stage + "Calls", 1);
        if (!success) trace.increment("failedStages", 1);
        log.info("agent_trace traceId={} taskId={} stage={} durationMs={} status={}",
                traceId, trace.taskId, stage, durationMs, success ? "SUCCESS" : "FAILED");
        persist(trace);
    }

    public void increment(String traceId, String metric, long amount) {
        if (traceId == null) return;
        TraceData trace = traces.get(traceId);
        if (trace != null) trace.increment(metric, amount);
    }

    public void incrementCurrent(String metric, long amount) {
        String traceId = currentTrace.get();
        if (traceId != null) increment(traceId, metric, amount);
    }

    public void valueCurrent(String metric, double value) {
        String traceId = currentTrace.get();
        TraceData trace = traceId == null ? null : traces.get(traceId);
        if (trace != null) trace.values.put(metric, value);
    }

    public void failCurrentStage(String stage, long startedNanos) {
        String traceId = currentTrace.get();
        if (traceId != null) stage(traceId, stage, startedNanos, false);
    }

    public void criticRound(boolean passed) {
        metrics.criticRound(passed);
        incrementCurrent("criticRounds", 1);
        if (passed) incrementCurrent("criticPassed", 1);
    }

    /** 模型调用最终失败（重试用尽、不可重试或超出预算）。 */
    public void modelFailure(String stage, long startedNanos) {
        metrics.llmCall(stage, false, System.nanoTime() - startedNanos);
        failCurrentStage(stage, startedNanos);
    }

    /**
     * 记录一次成功的模型调用。优先使用服务商返回的真实 Token 数；任一侧缺失时才按字符估算，
     * 并计入 {@code tokenUsageEstimatedCalls}，方便判断预算数字有多少是估出来的。
     */
    public void modelCall(String stage,
                          Integer reportedInputTokens,
                          Integer reportedOutputTokens,
                          String prompt,
                          String response,
                          double inputPricePerMillion,
                          double outputPricePerMillion,
                          long startedNanos) {
        boolean estimated = reportedInputTokens == null || reportedOutputTokens == null;
        long inputTokens = reportedInputTokens == null ? estimateTokens(prompt) : reportedInputTokens;
        long outputTokens = reportedOutputTokens == null ? estimateTokens(response) : reportedOutputTokens;
        metrics.llmCall(stage, true, System.nanoTime() - startedNanos);
        metrics.tokens(stage, inputTokens, outputTokens);

        String traceId = currentTrace.get();
        TraceData trace = traceId == null ? null : traces.get(traceId);
        if (trace == null) return;
        trace.increment("modelCalls", 1);
        trace.increment("inputTokens", inputTokens);
        trace.increment("outputTokens", outputTokens);
        if (estimated) trace.increment("tokenUsageEstimatedCalls", 1);
        trace.cost.add(
                inputTokens * inputPricePerMillion / 1_000_000D
                        + outputTokens * outputPricePerMillion / 1_000_000D);
        stage(traceId, stage, startedNanos, true);
    }

    public BudgetUsage currentUsage() {
        String traceId = currentTrace.get();
        TraceData trace = traceId == null ? null : traces.get(traceId);
        return trace == null
                ? new BudgetUsage(0, 0)
                : new BudgetUsage(
                trace.counterValue("inputTokens") + trace.counterValue("outputTokens"),
                trace.cost.sum());
    }

    public record BudgetUsage(long totalTokens, double cost) { }

    public Map<String, Object> latest(Long taskId, String goal) {
        return latest(taskId, goal, AnalysisMode.GENERAL);
    }

    public Map<String, Object> latest(Long taskId, String goal, AnalysisMode mode) {
        String goalDigest = AnalysisTaskKeys.goalDigest(goal, mode);
        String taskKey = taskKey(taskId, goalDigest);
        String traceId = latestTraceByTask.get(taskKey);
        TraceData trace = traceId == null ? null : traces.get(traceId);
        if (trace != null) return trace.snapshot();
        try {
            if (traceId == null) {
                traceId = redisTemplate.opsForValue().get(
                        latestTraceKey(taskId, goalDigest));
            }
            String snapshot = traceId == null ? null : redisTemplate.opsForValue().get(traceKey(traceId));
            return snapshot == null
                    ? Map.of()
                    : objectMapper.readValue(snapshot, new TypeReference<Map<String, Object>>() { });
        } catch (Exception e) {
            log.warn("agent_trace_read_failed taskId={}", taskId, e);
            return Map.of();
        }
    }

    public void deleteTask(Long taskId) {
        String prefix = taskId + ":";
        Set<String> traceIds = new HashSet<>();
        latestTraceByTask.entrySet().removeIf(entry -> {
            if (!entry.getKey().startsWith(prefix)) return false;
            traceIds.add(entry.getValue());
            return true;
        });
        try {
            Set<String> latestKeys = redisTemplate.opsForSet().members(traceIndexKey(taskId));
            if (latestKeys != null) {
                for (String latestKey : latestKeys) {
                    String traceId = redisTemplate.opsForValue().get(latestKey);
                    if (traceId != null) traceIds.add(traceId);
                }
                redisTemplate.delete(latestKeys);
            }
            traceIds.forEach(traceId -> redisTemplate.delete(traceKey(traceId)));
            redisTemplate.delete(traceIndexKey(taskId));
        } catch (RuntimeException e) {
            log.warn("agent_trace_cleanup_failed taskId={}", taskId, e);
        }
        traceIds.forEach(traces::remove);
    }

    private void persist(TraceData trace) {
        try {
            redisTemplate.opsForValue().set(
                    traceKey(trace.traceId), objectMapper.writeValueAsString(trace.snapshot()), TRACE_TTL);
            String latestKey = latestTraceKey(trace.taskId, trace.goalDigest);
            redisTemplate.opsForValue().set(
                    latestKey, trace.traceId, TRACE_TTL);
            redisTemplate.opsForSet().add(traceIndexKey(trace.taskId), latestKey);
            redisTemplate.expire(traceIndexKey(trace.taskId), TRACE_TTL);
        } catch (Exception e) {
            log.warn("agent_trace_persist_failed traceId={} taskId={}", trace.traceId, trace.taskId, e);
        }
    }

    private String traceKey(String traceId) {
        return "agent:trace:" + traceId;
    }

    private String latestTraceKey(Long taskId, String goalDigest) {
        return "agent:trace:task:" + taskId + ":" + goalDigest;
    }

    private String traceIndexKey(Long taskId) {
        return "agent:trace:task:" + taskId + ":goals";
    }

    private String taskKey(Long taskId, String goalDigest) {
        return taskId + ":" + goalDigest;
    }

    private long estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        long nonAscii = text.codePoints().filter(codePoint -> codePoint > 127).count();
        long ascii = text.codePoints().count() - nonAscii;
        return Math.max(1, nonAscii + (ascii + 3) / 4);
    }

    private static class TraceData {
        private final String traceId;
        private final Long taskId;
        private final String goalDigest;
        private final String taskKey;
        private final Instant startedAt = Instant.now();
        private final Map<String, Long> stageDurations = new ConcurrentHashMap<>();
        private final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
        private final Map<String, Double> values = new ConcurrentHashMap<>();
        private final DoubleAdder cost = new DoubleAdder();

        private TraceData(String traceId, Long taskId, String goalDigest, String taskKey) {
            this.traceId = traceId;
            this.taskId = taskId;
            this.goalDigest = goalDigest;
            this.taskKey = taskKey;
        }

        private void increment(String metric, long amount) {
            counters.computeIfAbsent(metric, key -> new LongAdder()).add(amount);
        }

        private long counterValue(String metric) {
            LongAdder value = counters.get(metric);
            return value == null ? 0 : value.sum();
        }

        private Map<String, Object> snapshot() {
            Map<String, Long> counterSnapshot = new LinkedHashMap<>();
            counters.forEach((key, value) -> counterSnapshot.put(key, value.sum()));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("traceId", traceId);
            result.put("taskId", taskId);
            result.put("goalDigest", goalDigest);
            result.put("startedAt", startedAt);
            result.put("stageDurationMs", new LinkedHashMap<>(stageDurations));
            result.put("counters", counterSnapshot);
            result.put("values", new LinkedHashMap<>(values));
            result.put("cost", cost.sum());
            return result;
        }
    }
}
