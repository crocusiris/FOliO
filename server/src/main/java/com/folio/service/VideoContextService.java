package com.folio.service;

import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoContext.Branch;
import com.folio.dto.VideoContext.Picture;
import com.folio.utils.FfmpegUtils;
import com.folio.utils.MinioUtils;
import com.folio.utils.OcrUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class VideoContextService {

    private static final Logger log = LoggerFactory.getLogger(VideoContextService.class);
    private static final String EVIDENCE_OBJECT_PREFIX = "evidence-frames";
    private static final long FALLBACK_FRAME_INTERVAL_MS = 30_000L;
    private static final int DEFAULT_FRAME_CONCURRENCY = 3;
    private static final int MAX_FRAME_CONCURRENCY = 3;
    private static final long FRAME_CANCEL_WAIT_SECONDS = 8L;
    private static final int TASK_QUEUED = 0;
    private static final int TASK_RUNNING = 1;
    private static final int TASK_CANCELLED_BEFORE_START = 2;
    private static final Pattern PTS_TIME = Pattern.compile("pts_time:([0-9.]+)");
    private static final AtomicInteger LOCAL_FRAME_WORKER_SEQ = new AtomicInteger();

    private final SegmentedTranscriptionService transcriptionService;
    private final OcrUtils ocrUtils;
    private final MinioUtils minioUtils;
    private final ThreadPoolTaskExecutor asrExecutor;
    private final ThreadPoolTaskExecutor ocrExecutor;
    private final ThreadPoolTaskExecutor ocrFrameExecutor;
    private final FfmpegUtils ffmpegUtils;
    private final AgentTelemetry telemetry;
    private final int frameConcurrency;

    @Autowired
    public VideoContextService(SegmentedTranscriptionService transcriptionService,
                               OcrUtils ocrUtils,
                               MinioUtils minioUtils,
                               @Qualifier("asrExecutor") ThreadPoolTaskExecutor asrExecutor,
                               @Qualifier("ocrExecutor") ThreadPoolTaskExecutor ocrExecutor,
                               @Qualifier("ocrFrameExecutor") ThreadPoolTaskExecutor ocrFrameExecutor,
                               FfmpegUtils ffmpegUtils,
                               AgentTelemetry telemetry) {
        this(transcriptionService, ocrUtils, minioUtils, asrExecutor, ocrExecutor,
                ocrFrameExecutor, ffmpegUtils, telemetry, resolveConcurrency(ocrFrameExecutor));
    }

    public VideoContextService(SegmentedTranscriptionService transcriptionService,
                               OcrUtils ocrUtils,
                               MinioUtils minioUtils,
                               ThreadPoolTaskExecutor asrExecutor,
                               ThreadPoolTaskExecutor ocrExecutor,
                               AgentTelemetry telemetry) {
        this(transcriptionService, ocrUtils, minioUtils, asrExecutor, ocrExecutor,
                null, new FfmpegUtils(""), telemetry, DEFAULT_FRAME_CONCURRENCY);
    }

    VideoContextService(SegmentedTranscriptionService transcriptionService,
                        OcrUtils ocrUtils,
                        MinioUtils minioUtils,
                        ThreadPoolTaskExecutor asrExecutor,
                        ThreadPoolTaskExecutor ocrExecutor,
                        ThreadPoolTaskExecutor ocrFrameExecutor,
                        FfmpegUtils ffmpegUtils,
                        AgentTelemetry telemetry,
                        int frameConcurrency) {
        if (ocrFrameExecutor != null && ocrFrameExecutor == ocrExecutor) {
            throw new IllegalArgumentException("ocrFrameExecutor 不可与 ocrExecutor 复用同一线程池");
        }
        this.transcriptionService = transcriptionService;
        this.ocrUtils = ocrUtils;
        this.minioUtils = minioUtils;
        this.asrExecutor = asrExecutor;
        this.ocrExecutor = ocrExecutor;
        this.ocrFrameExecutor = ocrFrameExecutor;
        this.ffmpegUtils = ffmpegUtils;
        this.telemetry = telemetry;
        this.frameConcurrency = Math.max(1, Math.min(MAX_FRAME_CONCURRENCY, frameConcurrency));
    }

    private static int resolveConcurrency(ThreadPoolTaskExecutor executor) {
        if (executor == null) return DEFAULT_FRAME_CONCURRENCY;
        int core = executor.getCorePoolSize();
        return core > 0 ? Math.max(1, Math.min(MAX_FRAME_CONCURRENCY, core)) : DEFAULT_FRAME_CONCURRENCY;
    }

    public VideoContext build(String videoPath, String userGoal) {
        return build(videoPath, userGoal, null);
    }

    public VideoContext build(String videoPath, String userGoal, String traceId) {
        return extract(videoPath, userGoal, traceId, null);
    }

    public VideoContext recover(VideoContext previous, String userGoal, String traceId) {
        if (previous.incompleteBranches().isEmpty()) return previous.withGoal(userGoal);
        return extract(previous.source(), userGoal, traceId, previous);
    }

    private VideoContext extract(String videoPath, String userGoal, String traceId, VideoContext previous) {
        boolean runAsr = previous == null || previous.incompleteBranches().contains(Branch.ASR);
        boolean runOcr = previous == null || previous.incompleteBranches().contains(Branch.OCR);
        AtomicBoolean partialSpeech = new AtomicBoolean();
        AtomicBoolean partialFrames = new AtomicBoolean();
        Path workDir = Path.of(System.getProperty("java.io.tmpdir"), "video-context-" + UUID.randomUUID());
        List<String> uploadedEvidenceFrames = new CopyOnWriteArrayList<>();
        AtomicBoolean workDirRetained = new AtomicBoolean(false);
        CountDownLatch branchesFinished = new CountDownLatch((runAsr ? 1 : 0) + (runOcr ? 1 : 0));
        boolean cleanupWorkDir = true;
        try {
            Files.createDirectories(workDir);
            // 上传到 MinIO 的视频单次落到工作目录临时文件供 ASR 和抽帧共用，避免两次 HTTP 读取与定位。
            String readableVideoPath = resolveReadableVideoPath(videoPath, workDir);
            // 两条分支各跑各的，单路挂掉还能带着另一半信息继续往下走。
            Future<BranchResult<TranscriptSegment>> transcriptFuture = runAsr
                    ? submitBranch(asrExecutor, branchesFinished, () -> transcriptionService.transcribe(
                            readableVideoPath, workDir.resolve("audio"), traceId, () -> partialSpeech.set(true)))
                    : CompletableFuture.completedFuture(BranchResult.success(savedTranscript(previous)));
            Future<BranchResult<Picture>> frameFuture = runOcr
                    ? submitBranch(ocrExecutor, branchesFinished, () -> extractKeyFrames(
                            readableVideoPath, videoPath, workDir.resolve("frames"), traceId,
                            uploadedEvidenceFrames, workDirRetained, partialFrames))
                    : CompletableFuture.completedFuture(BranchResult.success(previous.recoveryFrames()));
            try {
                long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(60);
                BranchResult<TranscriptSegment> transcriptResult = awaitBranch(transcriptFuture, deadline);
                BranchResult<Picture> frameResult = awaitBranch(frameFuture, deadline);
                return finishContext(
                        videoPath, userGoal, traceId, transcriptResult, frameResult, uploadedEvidenceFrames,
                        workDir.resolve("audio"), partialSpeech.get(), partialFrames.get(), previous);
            } catch (TimeoutException e) {
                cleanupWorkDir = cancelBranches(branchesFinished, transcriptFuture, frameFuture);
                throw new IllegalStateException("VideoContext 分支处理超过总时间预算", e);
            } catch (InterruptedException e) {
                cleanupWorkDir = cancelBranches(branchesFinished, transcriptFuture, frameFuture);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("VideoContext 构建被中断", e);
            } catch (ExecutionException e) {
                cleanupWorkDir = cancelBranches(branchesFinished, transcriptFuture, frameFuture);
                throw new IllegalStateException("VideoContext 分支执行失败", e.getCause());
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            deleteEvidenceFrames(uploadedEvidenceFrames);
            throw new IllegalStateException("VideoContext 构建失败", e);
        } finally {
            if (cleanupWorkDir && !workDirRetained.get()) {
                deleteDirectory(workDir);
            } else {
                log.warn("video_context_workdir_retained path={} reason=branch_still_running", workDir);
            }
        }
    }

    public void deleteEvidenceFrames(VideoContext context) {
        if (context == null) return;
        deleteEvidenceFrames(context.segments().stream()
                .flatMap(segment -> segment.evidenceFrames().stream())
                .distinct()
                .toList());
    }

    private String resolveReadableVideoPath(String videoPath, Path workDir) throws InterruptedException {
        if (videoPath == null || videoPath.isBlank()) {
            return videoPath;
        }
        if (minioUtils.isManagedFile(videoPath)) {
            try {
                Path localized = minioUtils.downloadManagedFile(videoPath, workDir);
                if (localized != null && Files.isRegularFile(localized)) {
                    return localized.toAbsolutePath().toString();
                }
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted() || isInterruptedFailure(e)) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedException("VideoContext 视频本地化被中断");
                }
                log.warn("video_context_localize_failed_fallback_presigned path={}", videoPath, e);
            }
        }
        return minioUtils.internalReadableSource(videoPath);
    }

    private void deleteEvidenceFrames(List<String> frames) {
        frames.stream()
                .filter(frame -> minioUtils.isManagedFile(frame, EVIDENCE_OBJECT_PREFIX))
                .distinct()
                .forEach(frame -> {
                    try {
                        minioUtils.removeFile(frame);
                    } catch (RuntimeException e) {
                        log.warn("evidence_frame_cleanup_failed frame={}", frame, e);
                    }
                });
    }

    private static List<TranscriptSegment> savedTranscript(VideoContext context) {
        return context.segments().stream()
                .filter(segment -> !segment.transcript().isBlank())
                .map(segment -> new TranscriptSegment(segment.startMs(), segment.endMs(), segment.transcript()))
                .toList();
    }

    private VideoContext finishContext(String videoPath,
                                       String userGoal,
                                       String traceId,
                                       BranchResult<TranscriptSegment> transcriptResult,
                                       BranchResult<Picture> frameResult,
                                       List<String> uploadedEvidenceFrames,
                                       Path audioDir, boolean partialSpeech, boolean partialFrames,
                                       VideoContext previous) {
        var incomplete = EnumSet.noneOf(Branch.class);
        if (transcriptResult.failed() || partialSpeech) incomplete.add(Branch.ASR);
        if (frameResult.failed() || partialFrames) incomplete.add(Branch.OCR);
        if (previous != null && !incomplete.isEmpty()) {
            // 允许两路在不同轮次恢复。仍失败的分支沿用旧证据，避免覆盖可用的部分结果。
            if (incomplete.contains(Branch.OCR)) {
                deleteEvidenceFrames(uploadedEvidenceFrames);
                uploadedEvidenceFrames.clear();
                frameResult = BranchResult.success(previous.recoveryFrames());
            }
            if (incomplete.equals(previous.incompleteBranches())) {
                telemetry.increment(traceId, "contextRecoveryDeferred", 1);
                return previous.withGoal(userGoal);
            }
            if (incomplete.contains(Branch.ASR)) {
                transcriptResult = BranchResult.success(savedTranscript(previous));
            }
        }
        if (transcriptResult.failed() && frameResult.failed()) {
            IllegalStateException failure = new IllegalStateException(
                    "ASR 和 OCR 分支均失败", transcriptResult.error());
            failure.addSuppressed(frameResult.error());
            throw failure;
        }
        if (transcriptResult.failed()) {
            telemetry.increment(traceId, "asrBranchFailures", 1);
            log.warn("video_context_asr_branch_failed", transcriptResult.error());
        }
        if (frameResult.failed()) {
            telemetry.increment(traceId, "ocrBranchFailures", 1);
            log.warn("video_context_ocr_branch_failed", frameResult.error());
            deleteEvidenceFrames(uploadedEvidenceFrames);
            uploadedEvidenceFrames.clear();
        }
        List<VideoContext.VideoSegment> segments = merge(transcriptResult.items(), frameResult.items());
        if (segments.isEmpty()) throw new IllegalStateException("视频未解析出有效语音或画面文字");
        List<Integer> waveform = AudioWaveform.read(audioDir);
        if (waveform.isEmpty() && previous != null) waveform = previous.waveform();
        return new VideoContext(videoPath, userGoal, segments, waveform, incomplete, frameResult.items());
    }

    private <T> Future<BranchResult<T>> submitBranch(
            ThreadPoolTaskExecutor executor,
            CountDownLatch branchesFinished,
            ThrowingSupplier<List<T>> work) {
        try {
            return executor.submit(() -> {
                try {
                    return BranchResult.success(work.get());
                } catch (Exception e) {
                    return BranchResult.failure(e);
                } finally {
                    branchesFinished.countDown();
                }
            });
        } catch (RuntimeException e) {
            branchesFinished.countDown();
            return CompletableFuture.completedFuture(BranchResult.failure(e));
        }
    }

    private <T> BranchResult<T> awaitBranch(Future<BranchResult<T>> future, long deadlineNanos)
            throws InterruptedException, ExecutionException, TimeoutException {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) throw new TimeoutException("VideoContext 总时间预算已耗尽");
        return future.get(remainingNanos, TimeUnit.NANOSECONDS);
    }

    private boolean cancelBranches(CountDownLatch branchesFinished, Future<?>... futures) {
        for (Future<?> future : futures) {
            if (future != null && !future.isDone()) future.cancel(true);
        }
        try {
            return branchesFinished.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private List<Picture> extractKeyFrames(String videoPath,
                                             String fallbackVideoSource,
                                             Path frameDir,
                                             String traceId,
                                             List<String> uploadedEvidenceFrames,
                                             AtomicBoolean workDirRetained, AtomicBoolean partialFrames) throws Exception {
        Files.createDirectories(frameDir);
        List<Long> timestamps = new ArrayList<>();
        ffmpegUtils.extractKeyFrames(
                videoPath,
                frameDir.resolve("frame_%06d.jpg"),
                line -> appendTimestamp(line, timestamps));

        List<Path> frameFiles;
        try (var paths = Files.list(frameDir)) {
            frameFiles = paths.filter(Files::isRegularFile).sorted().toList();
        }

        List<SelectedFrame> selectedFrames = selectDeduplicatedFrames(frameFiles, timestamps);
        if (selectedFrames.isEmpty()) {
            return List.of();
        }
        return processSelectedFrames(
                selectedFrames, fallbackVideoSource, traceId, uploadedEvidenceFrames, workDirRetained, partialFrames);
    }

    private List<SelectedFrame> selectDeduplicatedFrames(List<Path> frameFiles, List<Long> timestamps)
            throws Exception {
        List<SelectedFrame> selected = new ArrayList<>();
        FrameSignature previous = null;
        for (int i = 0; i < frameFiles.size(); i++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("关键帧去重已取消");
            }
            Path frameFile = frameFiles.get(i);
            FrameSignature current = FrameSignature.read(frameFile);
            if (current != null && current.matches(previous)) continue;
            previous = current;
            long timestampMs = i < timestamps.size() ? timestamps.get(i) : i * FALLBACK_FRAME_INTERVAL_MS;
            selected.add(new SelectedFrame(selected.size(), frameFile, timestampMs));
        }
        return selected;
    }

    private List<Picture> processSelectedFrames(List<SelectedFrame> selectedFrames,
                                                  String fallbackVideoSource,
                                                  String traceId,
                                                  List<String> uploadedEvidenceFrames,
                                                  AtomicBoolean workDirRetained, AtomicBoolean partialFrames) throws Exception {
        int total = selectedFrames.size();
        int concurrency = Math.min(frameConcurrency, total);
        ExecutorService fallbackExecutor = null;
        Executor targetExecutor = ocrFrameExecutor;
        if (targetExecutor == null) {
            fallbackExecutor = Executors.newFixedThreadPool(concurrency, runnable -> {
                Thread thread = new Thread(
                        runnable, "OCR-Frame-Local-" + LOCAL_FRAME_WORKER_SEQ.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
            targetExecutor = fallbackExecutor;
        }

        ExecutorCompletionService<FrameOutcome> completionService = new ExecutorCompletionService<>(targetExecutor);
        Map<Future<FrameOutcome>, FrameTaskHandle> activeHandles = new LinkedHashMap<>();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Picture[] orderedParts = new Picture[total];
        int failedFrames = 0;
        boolean completedNormally = false;

        try {
            int nextToSubmit = 0;
            int completed = 0;

            while (nextToSubmit < concurrency) {
                submitFrameTask(completionService, activeHandles, selectedFrames.get(nextToSubmit++),
                        fallbackVideoSource, traceId, uploadedEvidenceFrames, cancelled);
            }

            while (completed < total) {
                Future<FrameOutcome> finishedFuture = completionService.take();
                activeHandles.remove(finishedFuture);
                completed++;
                FrameOutcome outcome = unwrapFrameOutcome(finishedFuture);
                if (outcome.ocrFailed()) {
                    failedFrames++;
                } else if (outcome.framePart() != null) {
                    orderedParts[outcome.index()] = outcome.framePart();
                }
                if (nextToSubmit < total) {
                    submitFrameTask(completionService, activeHandles, selectedFrames.get(nextToSubmit++),
                            fallbackVideoSource, traceId, uploadedEvidenceFrames, cancelled);
                }
            }
            completedNormally = true;
        } catch (InterruptedException e) {
            cancelled.set(true);
            Thread.currentThread().interrupt();
            throw e;
        } catch (Exception | Error e) {
            cancelled.set(true);
            throw e;
        } finally {
            if (!completedNormally) {
                cancelled.set(true);
            }
            boolean allQuiesced = cancelAndAwaitFrameTasks(activeHandles.values());
            if (!allQuiesced) {
                workDirRetained.set(true);
            }
            if (fallbackExecutor != null) {
                fallbackExecutor.shutdownNow();
            }
        }

        List<Picture> result = new ArrayList<>(total);
        for (Picture part : orderedParts) {
            if (part != null) result.add(part);
        }
        if (failedFrames > 0) partialFrames.set(true);
        if (result.isEmpty() && failedFrames > 0) {
            throw new IllegalStateException("所有 OCR 关键帧均处理失败");
        }
        return result;
    }

    private void submitFrameTask(ExecutorCompletionService<FrameOutcome> completionService,
                                 Map<Future<FrameOutcome>, FrameTaskHandle> activeHandles,
                                 SelectedFrame frame,
                                 String fallbackVideoSource,
                                 String traceId,
                                 List<String> uploadedEvidenceFrames,
                                 AtomicBoolean cancelled) throws InterruptedException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("OCR 关键帧处理已取消");
        }
        AtomicInteger state = new AtomicInteger(TASK_QUEUED);
        CountDownLatch done = new CountDownLatch(1);
        Future<FrameOutcome> future = completionService.submit(() -> {
            if (!state.compareAndSet(TASK_QUEUED, TASK_RUNNING)) {
                return FrameOutcome.cancelled(frame.index());
            }
            try {
                return processSingleFrame(frame, fallbackVideoSource, traceId, uploadedEvidenceFrames, cancelled);
            } finally {
                done.countDown();
            }
        });
        activeHandles.put(future, new FrameTaskHandle(future, state, done));
    }

    private FrameOutcome processSingleFrame(SelectedFrame frame,
                                            String fallbackVideoSource,
                                            String traceId,
                                            List<String> uploadedEvidenceFrames,
                                            AtomicBoolean cancelled) throws InterruptedException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("OCR 关键帧任务已取消");
        }
        Path frameFile = frame.file();
        long timestampMs = frame.timestampMs();
        String ocrText;
        try {
            telemetry.increment(traceId, "ocrCalls", 1);
            ocrText = ocrUtils.recognize(frameFile.toFile());
        } catch (RuntimeException e) {
            if (cancelled.get() || isInterruptedFailure(e)) {
                Thread.currentThread().interrupt();
                throw new InterruptedException("OCR 关键帧识别已取消");
            }
            telemetry.increment(traceId, "ocrFrameFailures", 1);
            log.warn("ocr_frame_failed frame={} timestampMs={}",
                    frameFile.getFileName(), timestampMs, e);
            return FrameOutcome.failed(frame.index());
        }

        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("OCR 关键帧上传前已取消");
        }

        String frameUrl;
        try {
            frameUrl = minioUtils.uploadLocalFile(
                    frameFile.toFile(),
                    frameFile.getFileName().toString(),
                    EVIDENCE_OBJECT_PREFIX);
            uploadedEvidenceFrames.add(frameUrl);
        } catch (Exception e) {
            if (cancelled.get() || isInterruptedFailure(e)) {
                Thread.currentThread().interrupt();
                throw new InterruptedException("OCR 关键帧上传已取消");
            }
            telemetry.increment(traceId, "frameUploadFailures", 1);
            log.warn("evidence_frame_upload_failed frame={} timestampMs={}",
                    frameFile.getFileName(), timestampMs, e);
            frameUrl = fallbackVideoSource + "#timestampMs=" + timestampMs;
        }

        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("OCR 关键帧上传后已取消");
        }

        return FrameOutcome.success(frame.index(), new Picture(timestampMs, ocrText, frameUrl));
    }

    private FrameOutcome unwrapFrameOutcome(Future<FrameOutcome> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) throw exception;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("OCR 关键帧任务执行失败", cause);
        }
    }

    private boolean cancelAndAwaitFrameTasks(Collection<FrameTaskHandle> handles) {
        if (handles.isEmpty()) return true;
        for (FrameTaskHandle handle : handles) {
            handle.future().cancel(true);
            if (handle.state().compareAndSet(TASK_QUEUED, TASK_CANCELLED_BEFORE_START)) {
                handle.done().countDown();
            }
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FRAME_CANCEL_WAIT_SECONDS);
        boolean interrupted = Thread.interrupted();
        boolean allQuiesced = true;
        try {
            for (FrameTaskHandle handle : handles) {
                while (handle.done().getCount() > 0) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        allQuiesced = false;
                        break;
                    }
                    try {
                        if (handle.done().await(remainingNanos, TimeUnit.NANOSECONDS)) {
                            break;
                        }
                        allQuiesced = false;
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return allQuiesced;
    }

    private static boolean isInterruptedFailure(Throwable error) {
        if (Thread.currentThread().isInterrupted()) return true;
        Throwable current = error;
        for (int depth = 0; current != null && depth < 10; depth++) {
            if (current instanceof InterruptedException) return true;
            if (current.getCause() == current) break;
            current = current.getCause();
        }
        return false;
    }

    private List<VideoContext.VideoSegment> merge(List<TranscriptSegment> transcripts, List<Picture> frames) {
        return VideoTimeline.assemble(
                transcripts,
                frames.stream()
                        .map(frame -> new VideoTimeline.Frame(frame.timestampMs(), frame.ocrText(), frame.frameName()))
                        .toList());
    }

    private void appendTimestamp(String line, List<Long> timestamps) {
        if (!line.contains("showinfo")) return;
        Matcher matcher = PTS_TIME.matcher(line);
        if (matcher.find()) {
            timestamps.add((long) (Double.parseDouble(matcher.group(1)) * 1000));
        }
    }

    private void deleteDirectory(Path directory) {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception e) {
                    log.warn("temporary_file_cleanup_failed path={}", path, e);
                }
            });
        } catch (Exception e) {
            log.warn("temporary_directory_cleanup_failed path={}", directory, e);
        }
    }

    private record SelectedFrame(int index, Path file, long timestampMs) {
    }

    private record FrameTaskHandle(Future<FrameOutcome> future, AtomicInteger state, CountDownLatch done) {
    }

    private record FrameOutcome(int index, Picture framePart, boolean ocrFailed) {
        private static FrameOutcome success(int index, Picture part) {
            return new FrameOutcome(index, part, false);
        }

        private static FrameOutcome failed(int index) {
            return new FrameOutcome(index, null, true);
        }

        private static FrameOutcome cancelled(int index) {
            return new FrameOutcome(index, null, false);
        }
    }

    private record BranchResult<T>(List<T> items, Exception error) {
        private static <T> BranchResult<T> success(List<T> items) {
            return new BranchResult<>(items, null);
        }

        private static <T> BranchResult<T> failure(Exception error) {
            return new BranchResult<>(List.of(), error);
        }

        private boolean failed() {
            return error != null;
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
