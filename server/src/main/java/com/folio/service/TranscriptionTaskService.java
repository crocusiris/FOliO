package com.folio.service;

import com.folio.dto.TaskStatus;
import com.folio.dto.TaskStage;
import com.folio.dto.TimedTranscript;
import com.folio.entity.MediaFile;
import com.folio.mapper.MediaFileMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

@Service
public class TranscriptionTaskService {

    private static final Logger log = LoggerFactory.getLogger(TranscriptionTaskService.class);
    private static final Duration ACTIVE_TTL = Duration.ofHours(2);

    private final MediaFileMapper mediaFileMapper;
    private final VideoTranscriptionService videoTranscriptionService;
    private final MediaService mediaService;
    private final StringRedisTemplate redisTemplate;
    private final TaskEventService taskEventService;

    public TranscriptionTaskService(MediaFileMapper mediaFileMapper,
                                    VideoTranscriptionService videoTranscriptionService,
                                    MediaService mediaService,
                                    StringRedisTemplate redisTemplate,
                                    TaskEventService taskEventService) {
        this.mediaFileMapper = mediaFileMapper;
        this.videoTranscriptionService = videoTranscriptionService;
        this.mediaService = mediaService;
        this.redisTemplate = redisTemplate;
        this.taskEventService = taskEventService;
    }

    public boolean queue(Long mediaId) {
        Boolean accepted = redisTemplate.opsForValue().setIfAbsent(activeKey(mediaId), "1", ACTIVE_TTL);
        if (!Boolean.TRUE.equals(accepted)) return false;
        setState(mediaId, TaskStatus.State.QUEUED, ACTIVE_TTL);
        taskEventService.publishTranscription(mediaId,
                TaskStatus.of(TaskStatus.State.QUEUED, "文字提取任务已排队"), TaskStage.QUEUED);
        return true;
    }

    @Async("aiTaskExecutor")
    public void transcribe(Long mediaId) {
        try {
            MediaFile mediaFile = mediaFileMapper.selectById(mediaId);
            if (mediaFile == null) return;
            setState(mediaId, TaskStatus.State.PROCESSING, ACTIVE_TTL);
            taskEventService.publishTranscription(mediaId,
                    TaskStatus.of(TaskStatus.State.PROCESSING, "正在识别视频语音"), TaskStage.ASR);
            TimedTranscript transcript = videoTranscriptionService.transcribe(
                    mediaService.internalReadableSource(mediaFile.getFilePath()));
            if (!mediaService.saveTranscript(mediaId, transcript)) return;
            mediaService.invalidateUserList(mediaFile.getUserId());
            setState(mediaId, TaskStatus.State.COMPLETED, Duration.ofDays(7));
            taskEventService.publishTranscription(mediaId,
                    TaskStatus.completed(transcript.text()), TaskStage.COMPLETED);
            log.info("transcription_completed mediaId={}", mediaId);
        } catch (Exception e) {
            setState(mediaId, TaskStatus.State.FAILED, Duration.ofHours(1));
            taskEventService.publishTranscription(mediaId,
                    TaskStatus.of(TaskStatus.State.FAILED, "文字提取失败，请稍后重试"), TaskStage.FAILED);
            log.error("transcription_failed mediaId={}", mediaId, e);
        } finally {
            clearActive(mediaId);
        }
    }

    public void rejectQueued(Long mediaId) {
        clearActive(mediaId);
        setState(mediaId, TaskStatus.State.FAILED, Duration.ofMinutes(10));
        taskEventService.publishTranscription(mediaId,
                TaskStatus.of(TaskStatus.State.FAILED, "任务队列已满，请稍后重试"), TaskStage.DISPATCH_FAILED);
    }

    public TaskStatus status(MediaFile mediaFile) {
        return status(mediaFile, false);
    }

    public TaskStatus eventStatus(MediaFile mediaFile) {
        return status(mediaFile, true);
    }

    private TaskStatus status(MediaFile mediaFile, boolean watchingTask) {
        TaskStatus runtime;
        try {
            runtime = runtimeStatus(mediaFile);
        } catch (RuntimeException e) {
            TaskStatus saved = savedStatus(mediaFile).orElseThrow(() -> e);
            log.warn("transcription_state_read_failed_using_saved_text mediaId={}", mediaFile.getId(), e);
            return saved;
        }
        // A retry can fail before the SSE connection opens. Report that failure to the watcher
        // while still allowing the reader to reopen the previously saved text.
        if (runtime.state() == TaskStatus.State.QUEUED || runtime.state() == TaskStatus.State.PROCESSING
                || (watchingTask && runtime.state() == TaskStatus.State.FAILED)) {
            return runtime;
        }
        return savedStatus(mediaFile).orElse(runtime);
    }

    private Optional<TaskStatus> savedStatus(MediaFile mediaFile) {
        if (mediaFile.getTranscriptText() != null && !mediaFile.getTranscriptText().isBlank()) {
            return Optional.of(TaskStatus.completed(mediaFile.getTranscriptText()));
        }
        return mediaService.findTranscript(mediaFile)
                .filter(t -> !t.incomplete() || !t.segments().isEmpty())
                .map(t -> TaskStatus.completed(t.text()));
    }

    private TaskStatus runtimeStatus(MediaFile mediaFile) {
        String stateValue = redisTemplate.opsForValue().get(stateKey(mediaFile.getId()));
        if (stateValue == null) {
            return Boolean.TRUE.equals(redisTemplate.hasKey(activeKey(mediaFile.getId())))
                    ? TaskStatus.of(TaskStatus.State.PROCESSING, "正在提取文字")
                    : TaskStatus.of(TaskStatus.State.NOT_STARTED, "尚未提交文字提取任务");
        }
        TaskStatus.State state;
        try {
            state = TaskStatus.State.valueOf(stateValue);
        } catch (IllegalArgumentException e) {
            log.warn("invalid_transcription_state mediaId={} state={}", mediaFile.getId(), stateValue);
            return TaskStatus.of(TaskStatus.State.NOT_STARTED, "任务状态不可用");
        }
        return switch (state) {
            case COMPLETED -> TaskStatus.completed(mediaFile.getTranscriptText());
            case FAILED -> TaskStatus.of(state, "文字提取失败，请稍后重试");
            case QUEUED, PROCESSING -> Boolean.TRUE.equals(redisTemplate.hasKey(activeKey(mediaFile.getId())))
                    ? TaskStatus.of(state, state == TaskStatus.State.QUEUED ? "文字提取任务已排队" : "正在提取文字")
                    : TaskStatus.of(TaskStatus.State.FAILED, "文字提取任务已中断，请重新提交");
            case NOT_STARTED -> TaskStatus.of(state, "尚未提交文字提取任务");
        };
    }

    private void setState(Long mediaId, TaskStatus.State state, Duration ttl) {
        try {
            redisTemplate.opsForValue().set(stateKey(mediaId), state.name(), ttl);
        } catch (RuntimeException e) {
            log.warn("transcription_state_write_failed mediaId={} state={}", mediaId, state, e);
        }
    }

    private void clearActive(Long mediaId) {
        try {
            redisTemplate.delete(activeKey(mediaId));
        } catch (RuntimeException e) {
            log.warn("transcription_active_cleanup_failed mediaId={}", mediaId, e);
        }
    }

    private String activeKey(Long mediaId) {
        return "transcription:active:" + mediaId;
    }

    private String stateKey(Long mediaId) {
        return "transcription:state:" + mediaId;
    }
}
