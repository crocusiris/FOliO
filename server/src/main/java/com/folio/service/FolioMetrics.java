package com.folio.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 业务指标统一出口，通过 Actuator 的 /actuator/prometheus 暴露。
 * 标签只用有限枚举值（阶段名、结果、判定方式），避免高基数把时序库撑爆。
 */
@Component
public class FolioMetrics {

    private final MeterRegistry registry;

    public FolioMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void llmCall(String stage, boolean success, long durationNanos) {
        Timer.builder("folio.llm.calls")
                .description("模型调用耗时")
                .tag("stage", stage)
                .tag("outcome", success ? "success" : "failure")
                .register(registry)
                .record(Duration.ofNanos(Math.max(0, durationNanos)));
    }

    public void tokens(String stage, long inputTokens, long outputTokens) {
        counter("folio.llm.tokens", "stage", stage, "direction", "input").increment(inputTokens);
        counter("folio.llm.tokens", "stage", stage, "direction", "output").increment(outputTokens);
    }

    public void criticRound(boolean passed) {
        counter("folio.agent.critic.rounds", "outcome", passed ? "passed" : "retry").increment();
    }

    public void evidenceVerdict(String method) {
        counter("folio.evidence.verdicts", "method", method).increment();
    }

    public void analysisTask(String outcome) {
        counter("folio.analysis.tasks", "outcome", outcome).increment();
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }
}
