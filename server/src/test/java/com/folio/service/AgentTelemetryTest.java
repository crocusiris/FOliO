package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

class AgentTelemetryTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AgentTelemetry telemetry = new AgentTelemetry(
            mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS), new ObjectMapper(), new FolioMetrics(registry));

    @AfterEach
    void clear() {
        telemetry.clear();
    }

    @Test
    void reportedTokenUsageDrivesBudgetAndCost() {
        telemetry.start(1L, "生成学习笔记");

        telemetry.modelCall("EXECUTOR", 1200, 300, "很长的提示词", "回答", 2.0, 8.0, System.nanoTime());

        AgentTelemetry.BudgetUsage usage = telemetry.currentUsage();
        assertThat(usage.totalTokens()).isEqualTo(1500);
        assertThat(usage.cost()).isCloseTo(1200 * 2.0 / 1_000_000 + 300 * 8.0 / 1_000_000,
                org.assertj.core.data.Offset.offset(1e-12));
        assertThat(counters(1L)).doesNotContainKey("tokenUsageEstimatedCalls");
        assertThat(registry.get("folio.llm.tokens").tag("direction", "input").counter().count()).isEqualTo(1200);
        assertThat(registry.get("folio.llm.calls").tag("outcome", "success").timer().count()).isEqualTo(1);
    }

    @Test
    void missingUsageFallsBackToEstimateAndIsFlagged() {
        telemetry.start(2L, "整理会议纪要");

        telemetry.modelCall("PLANNER", null, null, "你好世界", "abcdefgh", 0, 0, System.nanoTime());

        // 中文按每字 1 token，ASCII 按每 4 字符 1 token 估算。
        assertThat(telemetry.currentUsage().totalTokens()).isEqualTo(4 + 2);
        assertThat(counters(2L)).containsEntry("tokenUsageEstimatedCalls", 1L);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> counters(Long taskId) {
        String goal = taskId == 1L ? "生成学习笔记" : "整理会议纪要";
        return (Map<String, Object>) telemetry.latest(taskId, goal).get("counters");
    }
}
