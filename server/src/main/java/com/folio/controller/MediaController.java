package com.folio.controller;

import com.folio.common.ErrorCode;
import com.folio.common.Result;
import com.folio.dto.MediaSummary;
import com.folio.entity.MediaFile;
import com.folio.exception.BusinessException;
import com.folio.service.AuthService;
import com.folio.service.ChunkUploadService;
import com.folio.service.MediaIngestService;
import com.folio.service.MediaService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

@RestController
@RequestMapping("/media")
public class MediaController {

    private final ChunkUploadService chunkUploadService;
    private final MediaIngestService mediaIngestService;
    private final MediaService mediaService;
    private final AsyncTaskExecutor importExecutor;

    public MediaController(ChunkUploadService chunkUploadService,
                           MediaIngestService mediaIngestService,
                           MediaService mediaService,
                           @Qualifier("videoImportExecutor") AsyncTaskExecutor importExecutor) {
        this.chunkUploadService = chunkUploadService;
        this.mediaIngestService = mediaIngestService;
        this.mediaService = mediaService;
        this.importExecutor = importExecutor;
    }

    // 说明：下列方法上的 throws 源于 service 层声明了受检异常（throws Exception/IOException）。
    // 受检异常必须在编译期被处理，而 @RestControllerAdvice 只在运行期兜底，故此处显式向上抛出，
    // 由全局异常处理器统一转成 Result。更彻底的做法是收敛 service 的受检异常签名（留待 service 批次）。
    @PostMapping("/init-upload")
    public Result<String> initUpload(@RequestParam String filename,
                                     @RequestParam int totalChunks,
                                     @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) throws Exception {
        return Result.ok(chunkUploadService.initialize(filename, totalChunks, userId));
    }

    @GetMapping("/upload-status")
    public Result<Set<Integer>> uploadStatus(
            @RequestParam String uploadId,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return Result.ok(chunkUploadService.uploadedChunks(uploadId, userId));
    }

    @PostMapping("/upload-chunk")
    public Result<Void> uploadChunk(@RequestParam String uploadId,
                                    @RequestParam int chunkIndex,
                                    @RequestParam int totalChunks,
                                    @RequestParam("file") MultipartFile file,
                                    @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) throws Exception {
        chunkUploadService.uploadChunk(uploadId, chunkIndex, totalChunks, file, userId);
        return Result.ok();
    }

    @PostMapping("/complete-upload")
    public DeferredResult<Result<MediaSummary>> completeUpload(
            @RequestParam String uploadId,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return submitImport(() -> chunkUploadService.complete(uploadId, userId));
    }

    @PostMapping("/upload")
    public DeferredResult<Result<MediaSummary>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return submitImport(() -> mediaIngestService.ingestFile(file, userId));
    }

    @PostMapping("/upload-url")
    public DeferredResult<Result<MediaSummary>> uploadUrl(
            @RequestParam("url") String url,
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return submitImport(() -> mediaIngestService.ingestUrl(url, userId));
    }

    // 本地上传也可能需要转码，三种导入方式共享并发上限与超时取消逻辑。
    private DeferredResult<Result<MediaSummary>> submitImport(Callable<MediaFile> action) {
        DeferredResult<Result<MediaSummary>> task = new DeferredResult<>(Duration.ofMinutes(35).toMillis());
        var worker = importExecutor.submit(() -> {
            try {
                task.setResult(Result.ok(MediaSummary.from(action.call())));
            } catch (Exception e) {
                task.setErrorResult(e);
            }
        });
        task.onTimeout(() -> {
            task.setErrorResult(new BusinessException(ErrorCode.GATEWAY_TIMEOUT, "视频导入超时，请检查视频库后重试"));
            worker.cancel(true);
        });
        task.onError(error -> worker.cancel(true));
        return task;
    }

    @GetMapping("/list")
    public Result<List<MediaSummary>> getList(
            @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        return Result.ok(mediaService.listByUser(userId).stream()
                .map(MediaSummary::from)
                .toList());
    }

    @GetMapping("/playback")
    public Result<String> playback(@RequestParam Long id,
                                   @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        MediaFile mediaFile = mediaService.requireOwnedMedia(id, userId);
        return Result.ok(mediaService.readableSource(mediaFile.getFilePath()));
    }

    @DeleteMapping("/delete")
    public Result<Void> delete(@RequestParam("id") Long id,
                               @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        mediaService.deleteOwnedMedia(id, userId);
        return Result.ok();
    }
}
