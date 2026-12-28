package com.folio.controller;

import com.folio.common.ErrorCode;
import com.folio.common.Result;
import com.folio.dto.AgentFeedback;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisMode;
import com.folio.dto.AnalysisResult;
import com.folio.dto.RouteDecision;
import com.folio.dto.RouteRequest;
import com.folio.dto.TaskStatus;
import com.folio.dto.TaskEvent;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoEvidenceHit;
import com.folio.entity.MediaFile;
import com.folio.exception.BusinessException;
import com.folio.service.AgentCheckpointService;
import com.folio.service.AnalysisDispatchService;
import com.folio.service.AnalysisStatusService;
import com.folio.service.AgentEvaluationService;
import com.folio.service.AgentTelemetry;
import com.folio.service.AiService;
import com.folio.service.AuthService;
import com.folio.service.AgentLoopService;
import com.folio.service.FollowUpService;
import com.folio.service.MediaService;
import com.folio.service.TaskEventService;
import com.folio.service.VideoContextNotReadyException;
import com.folio.service.mode.ModeRouter;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

@RestController
@RequestMapping("/analysis")
public class AnalysisController {

    private static final Logger log = LoggerFactory.getLogger(AnalysisController.class);
    private static final int MAX_GOAL_LENGTH = 500;

    private final AiService aiService;
    private final AnalysisDispatchService dispatchService;
    private final AgentCheckpointService checkpointService;
    private final AgentEvaluationService evaluationService;
    private final AgentTelemetry telemetry;
    private final MediaService mediaService;
    private final TaskEventService taskEventService;
    private final AnalysisStatusService statusService;
    private final ModeRouter modeRouter;
    private final FollowUpService followUpService;
    private final Executor aiTaskExecutor;
    private final long streamTimeoutMs;

    public AnalysisController(AiService aiService,
                              AnalysisDispatchService dispatchService,
                              AgentCheckpointService checkpointService,
                              AgentEvaluationService evaluationService,
                              AgentTelemetry telemetry,
                              MediaService mediaService,
                              TaskEventService taskEventService,
                              AnalysisStatusService statusService,
                              ModeRouter modeRouter,
                              FollowUpService followUpService,
                              @Qualifier("aiTaskExecutor") Executor aiTaskExecutor,
                              @Value("${spring.mvc.async.request-timeout:180000}") long streamTimeoutMs) {
        this.aiService = aiService;
        this.dispatchService = dispatchService;
        this.checkpointService = checkpointService;
        this.evaluationService = evaluationService;
        this.telemetry = telemetry;
        this.mediaService = mediaService;
        this.taskEventService = taskEventService;
        this.statusService = statusService;
        this.modeRouter = modeRouter;
        this.followUpService = followUpService;
        this.aiTaskExecutor = aiTaskExecutor;
        this.streamTimeoutMs = streamTimeoutMs;
    }

    /**
     * 自动意图路由:仅凭分析目标文本,由 LLM 判定最合适的分析模式。
     *
     * <p>路由不依赖具体视频,故不做媒体归属校验;{@code userId} 由拦截器注入,确保仅登录用户可调用。
     * 返回的 {@link RouteDecision#mode()} 一定是<strong>具体</strong>模式(GENERAL/LEARNING/REVIEW/CREATION),
     * 前端拿到后即以该模式发起真正的分析请求,使提交、状态查询、重跑共用同一套任务身份 key。
     * 路由本身永不失败:内部异常会安全回退到 GENERAL。
     */
    @PostMapping("/route")
    public Result<RouteDecision> route(
            @Valid @RequestBody RouteRequest request,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return Result.ok(modeRouter.route(
                normalizeText(request.goal(), "分析目标"), userId));
    }

    @PostMapping("/ai")
    public ResponseEntity<Result<Void>> aiAnalyze(
            @RequestParam Long id,
            @RequestParam(defaultValue = "理解视频核心内容并生成结构化分析报告") String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        String normalizedGoal = normalizeText(goal, "分析目标");
        AnalysisMode analysisMode = AnalysisMode.fromRequest(mode);
        MediaFile mediaFile = mediaService.requireOwnedMedia(id, userId);
        AgentState existing = checkpointService.loadResult(id, normalizedGoal, analysisMode);
        if (existing != null && existing.incompleteBranches().isEmpty()) {
            // 已有可复用结果，是“已完成”而非“已受理”，用 200 与异步受理区分开。
            return ResponseEntity.ok(Result.ok());
        }
        return submissionResponse(dispatchService.submit(mediaFile, normalizedGoal, null, analysisMode));
    }

    @PostMapping("/follow-up")
    public CompletableFuture<Result<String>> followUp(
            @RequestParam Long id,
            @RequestParam String question,
            @RequestParam(required = false) String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        String normalizedQuestion = normalizeText(question, "追问内容");
        String normalizedGoal = goal == null || goal.isBlank()
                ? null : normalizeText(goal, "原始分析目标");
        mediaService.requireOwnedMedia(id, userId);
        requireVideoContext(id);
        dispatchService.requireAiQuota(userId);
        AnalysisMode analysisMode = AnalysisMode.fromRequest(mode);
        return runInteractive(() -> aiService.followUp(
                id, normalizedGoal, normalizedQuestion, analysisMode));
    }

    /**
     * 流式追问（快速路径）。事件依次为：evidence（检索命中的片段）→ token（逐字增量）
     * → done（引用列表与支持率），出错时发送 error 后结束。
     */
    @PostMapping(value = "/follow-up/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter followUpStream(
            @RequestParam Long id,
            @RequestParam String question,
            @RequestParam(required = false) String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        String normalizedQuestion = normalizeText(question, "追问内容");
        String normalizedGoal = goal == null || goal.isBlank()
                ? null : normalizeText(goal, "原始分析目标");
        mediaService.requireOwnedMedia(id, userId);
        requireVideoContext(id);
        dispatchService.requireAiQuota(userId);
        AnalysisMode analysisMode = AnalysisMode.fromRequest(mode);

        SseEmitter emitter = new SseEmitter(streamTimeoutMs);
        try {
            aiTaskExecutor.execute(() -> {
                try {
                    FollowUpService.Answer answer = followUpService.answer(
                            id, normalizedGoal, normalizedQuestion, analysisMode, new FollowUpService.Listener() {
                                @Override
                                public void onEvidence(List<VideoEvidenceHit> hits) {
                                    sendEvent(emitter, "evidence", hits);
                                }

                                @Override
                                public void onToken(String token) {
                                    sendEvent(emitter, "token", Map.of("text", token));
                                }
                            });
                    sendEvent(emitter, "done", Map.of(
                            "citations", answer.citations(),
                            "supportRate", answer.supportRate()));
                    emitter.complete();
                } catch (ClientGoneException e) {
                    emitter.complete();
                } catch (RuntimeException e) {
                    log.warn("follow_up_stream_failed mediaId={}", id, e);
                    try {
                        sendEvent(emitter, "error", Map.of("message", streamErrorMessage(e)));
                    } catch (ClientGoneException ignored) {
                        // 客户端已断开，没有人再接收错误事件。
                    }
                    emitter.complete();
                }
            });
        } catch (RejectedExecutionException e) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "AI 请求较多，请稍后再试");
        }
        return emitter;
    }

    @GetMapping("/evidence-search")
    public CompletableFuture<Result<List<VideoEvidenceHit>>> searchEvidence(
            @RequestParam Long id,
            @RequestParam String query,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        requireVideoContext(id);
        dispatchService.requireAiQuota(userId);
        String normalizedQuery = normalizeText(query, "检索问题");
        return runInteractive(() -> aiService.searchEvidence(id, normalizedQuery));
    }

    @PostMapping("/agent-feedback")
    public Result<Void> agentFeedback(
            @Valid @RequestBody AgentFeedback feedback,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        ensureRating(feedback);
        mediaService.requireOwnedMedia(feedback.mediaId(), userId);
        checkpointService.saveFeedback(
                feedback.normalized(AnalysisMode.fromRequest(feedback.mode())));
        return Result.ok();
    }

    @PostMapping("/agent-revise")
    public ResponseEntity<Result<Void>> reviseAgentResult(
            @Valid @RequestBody AgentFeedback feedback,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        ensureRating(feedback);
        MediaFile mediaFile = mediaService.requireOwnedMedia(feedback.mediaId(), userId);
        String revisedGoal = aiService.revisionGoal(feedback);
        AnalysisMode analysisMode = AnalysisMode.fromRequest(
                mode == null || mode.isBlank() ? feedback.mode() : mode);
        return submissionResponse(
                dispatchService.submit(mediaFile, revisedGoal, feedback, analysisMode));
    }

    @GetMapping("/agent-feedback")
    public Result<List<AgentFeedback>> agentFeedback(
            @RequestParam Long id,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        return Result.ok(checkpointService.loadFeedback(id));
    }

    @GetMapping("/agent-plan")
    public Result<AgentState.AgentPlan> agentPlan(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        return Result.ok(checkpointService.loadPlan(
                id, normalizeText(goal, "分析目标"), AnalysisMode.fromRequest(mode)));
    }

    public record Timeline(List<Integer> waveform, List<AnalysisResult.Evidence> evidence,
                           Set<VideoContext.Branch> incompleteBranches) {}

    @GetMapping("/timeline")
    public Result<Timeline> timeline(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        var state = checkpointService.loadResult(id, normalizeText(goal, "分析目标"), AnalysisMode.fromRequest(mode));
        var context = checkpointService.loadContext(id);
        return Result.ok(new Timeline(
                context == null ? List.of() : context.waveform(),
                state == null || state.result() == null ? List.of() : state.result().evidence(),
                state == null ? Set.of() : state.incompleteBranches()));
    }

    @GetMapping("/analysis-status")
    public Result<TaskStatus> analysisStatus(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        String normalizedGoal = normalizeText(goal, "分析目标");
        return Result.ok(statusService.current(id, normalizedGoal, AnalysisMode.fromRequest(mode)));
    }

    @GetMapping(value = "/analysis-events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter analysisEvents(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        String normalizedGoal = normalizeText(goal, "分析目标");
        AnalysisMode analysisMode = AnalysisMode.fromRequest(mode);
        return taskEventService.subscribe(
                id,
                TaskEventService.ANALYSIS,
                normalizedGoal,
                analysisMode,
                () -> TaskEvent.of(statusService.current(id, normalizedGoal, analysisMode),
                        statusService.stage(id, normalizedGoal, analysisMode)));
    }

    @GetMapping("/agent-evaluation")
    public Result<Map<String, Object>> agentEvaluation(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        return Result.ok(evaluationService.evaluate(
                id, normalizeText(goal, "分析目标"), AnalysisMode.fromRequest(mode)));
    }

    @GetMapping("/agent-trace")
    public Result<Map<String, Object>> agentTrace(
            @RequestParam Long id,
            @RequestParam String goal,
            @RequestParam(required = false) String mode,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.requireOwnedMedia(id, userId);
        return Result.ok(telemetry.latest(
                id, normalizeText(goal, "分析目标"), AnalysisMode.fromRequest(mode)));
    }

    /**
     * 请求参数的规整 + 校验：既做 trim 归一（结果参与幂等 key 计算，不能省），
     * 又限制长度。请求体（DTO）改用 Bean Validation，参数这里保留是因为它承担了归一职责。
     */
    private String normalizeText(String value, String field) {
        if (value == null || value.isBlank() || value.length() > MAX_GOAL_LENGTH) {
            throw new IllegalArgumentException(field + "不能为空且不能超过 " + MAX_GOAL_LENGTH + " 字");
        }
        return value.trim();
    }

    private void ensureRating(AgentFeedback feedback) {
        Integer rating = feedback.rating();
        if (rating != null && rating != -1 && rating != 1) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "rating 只能是 -1 或 1");
        }
    }

    private void requireVideoContext(Long mediaId) {
        if (checkpointService.loadContext(mediaId) == null) {
            throw new VideoContextNotReadyException();
        }
    }

    private void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            throw new ClientGoneException(e);
        }
    }

    private String streamErrorMessage(RuntimeException error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof BusinessException business) return business.getMessage();
            if (current instanceof VideoContextNotReadyException) return "视频还在解析，稍后再追问";
            if (current instanceof AgentLoopService.BudgetExceededException) return "这次追问超过了时长预算，可以把问题问得更具体一些";
            current = current.getCause();
        }
        return "追问失败，请稍后重试";
    }

    /** 写 SSE 失败说明客户端已经断开，用专门的异常让流式回调尽快停下。 */
    private static class ClientGoneException extends RuntimeException {
        ClientGoneException(Throwable cause) {
            super("follow-up stream client disconnected", cause);
        }
    }

    private <T> CompletableFuture<Result<T>> runInteractive(Supplier<T> action) {
        try {
            return CompletableFuture.supplyAsync(() -> Result.ok(action.get()), aiTaskExecutor);
        } catch (RejectedExecutionException e) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "AI 请求较多，请稍后再试");
        }
    }

    /**
     * 异步任务受理返回 202 Accepted：明确告诉客户端“已接单、结果稍后轮询/订阅”，
     * 与同步完成的 200 区分开，便于前端区分“已完成”“已受理”“需重试”三种状态。
     */
    private ResponseEntity<Result<Void>> submissionResponse(
            AnalysisDispatchService.SubmissionResult result) {
        return switch (result) {
            case ACCEPTED -> ResponseEntity.accepted().body(Result.ok());
            case RATE_LIMITED -> throw new BusinessException(ErrorCode.RATE_LIMITED, "系统繁忙，请稍后再试");
            case DUPLICATE -> throw new BusinessException(ErrorCode.CONFLICT, "相同视频和分析目标正在处理中");
            case FAILED -> throw new BusinessException(ErrorCode.INTERNAL_ERROR, "任务提交失败");
        };
    }
}
