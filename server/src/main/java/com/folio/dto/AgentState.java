package com.folio.dto;

import java.util.List;
import java.util.Set;

/**
 * 受控 AgentLoop 的显式状态：目标、计划、当前产物、Critic 反馈和轮次。
 */
public record AgentState(
        String goal,
        AgentPlan plan,
        AnalysisResult result,
        CriticResult critique,
        int round,
        Set<VideoContext.Branch> incompleteBranches
) {
    public AgentState(String goal, AgentPlan plan, AnalysisResult result, CriticResult critique, int round) {
        this(goal, plan, result, critique, round, Set.of());
    }

    public AgentState withIncompleteBranches(VideoContext context) {
        if (incompleteBranches.equals(context.incompleteBranches())) return this;
        return new AgentState(goal, plan, result, critique, round, context.incompleteBranches());
    }

    public AgentState {
        if (goal == null || goal.isBlank()) throw new IllegalArgumentException("agent goal is required");
        if (round < 0) throw new IllegalArgumentException("agent round cannot be negative");
        goal = goal.trim();
        incompleteBranches = incompleteBranches == null ? Set.of() : Set.copyOf(incompleteBranches);
    }

    public record AgentPlan(
            String understoodGoal,
            List<String> tasks
    ) {
        public AgentPlan {
            understoodGoal = understoodGoal == null ? "" : understoodGoal.trim();
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }

    public record CriticResult(
            boolean passed,
            List<String> feedback,
            List<String> missingRequirements,
            List<String> unsupportedClaims,
            List<Long> requiredTimestamps
    ) {
        public CriticResult {
            feedback = feedback == null ? List.of() : List.copyOf(feedback);
            missingRequirements = missingRequirements == null ? List.of() : List.copyOf(missingRequirements);
            unsupportedClaims = unsupportedClaims == null ? List.of() : List.copyOf(unsupportedClaims);
            requiredTimestamps = requiredTimestamps == null ? List.of() : List.copyOf(requiredTimestamps);
        }
    }
}
