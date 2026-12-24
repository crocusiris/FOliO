package com.folio.service;

import java.util.concurrent.TimeUnit;

/**
 * Carries the current Agent deadline through the synchronous orchestration thread.
 * Model calls use the remaining time as their own timeout, so a slow provider cannot
 * silently run past the task budget.
 */
public final class AgentExecutionBudget {

    private static final ThreadLocal<Long> DEADLINE_NANOS = new ThreadLocal<>();

    private AgentExecutionBudget() {
    }

    public static Scope open(long maxDurationMs) {
        if (maxDurationMs < 1) throw new IllegalArgumentException("Agent 执行时长预算必须大于 0");
        return openAt(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxDurationMs));
    }

    static long currentDeadlineNanos() {
        Long deadline = DEADLINE_NANOS.get();
        return deadline == null ? Long.MAX_VALUE : deadline;
    }

    static Scope openAt(long deadlineNanos) {
        Long previous = DEADLINE_NANOS.get();
        long effective = previous == null ? deadlineNanos : Math.min(previous, deadlineNanos);
        if (effective == Long.MAX_VALUE) {
            DEADLINE_NANOS.remove();
        } else {
            DEADLINE_NANOS.set(effective);
        }
        return () -> {
            if (previous == null) {
                DEADLINE_NANOS.remove();
            } else {
                DEADLINE_NANOS.set(previous);
            }
        };
    }

    public static long remainingMillis() {
        Long deadline = DEADLINE_NANOS.get();
        if (deadline == null) return Long.MAX_VALUE;
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0) throw new DeadlineExceededException("Agent 已耗尽执行时长预算");
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }

    public static void check(String stage) {
        try {
            remainingMillis();
        } catch (DeadlineExceededException e) {
            throw new DeadlineExceededException(stage + " 后终止：" + e.getMessage());
        }
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    public static class DeadlineExceededException extends IllegalStateException {
        public DeadlineExceededException(String message) {
            super(message);
        }
    }
}
