package com.folio.service;

import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;
import com.folio.utils.FfmpegUtils;
import com.folio.utils.MinioUtils;
import com.folio.utils.OcrUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VideoContextServiceTest {

    private final List<ThreadPoolTaskExecutor> executors = new ArrayList<>();

    @AfterEach
    void tearDownExecutors() {
        for (ThreadPoolTaskExecutor executor : executors) {
            executor.shutdown();
        }
        executors.clear();
    }

    @Test
    void downloadsManagedMinioVideoOnceIntoSharedWorkDirAndCleansUp() throws Exception {
        String minioUrl = "http://minio:9000/media/videos/cs-lecture.mp4";
        SegmentedTranscriptionService transcription = mock(SegmentedTranscriptionService.class);
        OcrUtils ocr = mock(OcrUtils.class);
        MinioUtils minio = mock(MinioUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);

        AtomicReference<Path> workDirRef = new AtomicReference<>();
        AtomicReference<Path> localizedFileRef = new AtomicReference<>();
        AtomicReference<String> asrInputRef = new AtomicReference<>();
        AtomicReference<String> ocrInputRef = new AtomicReference<>();

        when(minio.isManagedFile(minioUrl)).thenReturn(true);
        when(minio.downloadManagedFile(eq(minioUrl), any(Path.class))).thenAnswer(call -> {
            Path workDir = call.getArgument(1);
            workDirRef.set(workDir);
            Path local = Files.writeString(workDir.resolve("source.mp4"), "video-content");
            localizedFileRef.set(local);
            return local;
        });
        when(transcription.transcribe(anyString(), any(Path.class), eq("trace-1"))).thenAnswer(call -> {
            String path = call.getArgument(0);
            asrInputRef.set(path);
            assertThat(Files.isRegularFile(Path.of(path))).isTrue();
            return List.of(new TranscriptSegment(0L, 5_000L, "开场讲解"));
        });
        doAnswer(call -> {
            String path = call.getArgument(0);
            Path pattern = call.getArgument(1);
            @SuppressWarnings("unchecked")
            Consumer<String> lineConsumer = call.getArgument(2);
            ocrInputRef.set(path);
            assertThat(Files.isRegularFile(Path.of(path))).isTrue();
            writeDistinctFrame(pattern.getParent().resolve("frame_000001.jpg"), 0);
            lineConsumer.accept("[Parsed_showinfo_1] n:0 pts_time:1.500");
            return null;
        }).when(ffmpeg).extractKeyFrames(anyString(), any(Path.class), any());

        when(ocr.recognize(any(File.class))).thenReturn("课程标题");
        when(minio.uploadLocalFile(any(File.class), eq("frame_000001.jpg"), eq("evidence-frames")))
                .thenReturn("http://minio:9000/media/evidence-frames/frame_000001.jpg");

        VideoContextService service = new VideoContextService(
                transcription, ocr, minio,
                newExecutor("ASR-", 1), newExecutor("OCR-", 1), newExecutor("OCR-Frame-", 2),
                ffmpeg, telemetry);

        VideoContext context = service.build(minioUrl, "总结课程", "trace-1");

        String expectedLocal = localizedFileRef.get().toAbsolutePath().toString();
        assertThat(asrInputRef.get()).isEqualTo(expectedLocal);
        assertThat(ocrInputRef.get()).isEqualTo(expectedLocal);
        assertThat(context.source()).isEqualTo(minioUrl);
        assertThat(context.segments()).singleElement().satisfies(segment -> {
            assertThat(segment.transcript()).isEqualTo("开场讲解");
            assertThat(segment.ocrTexts()).containsExactly("课程标题");
            assertThat(segment.evidenceFrames())
                    .containsExactly("http://minio:9000/media/evidence-frames/frame_000001.jpg");
        });
        verify(minio, times(1)).downloadManagedFile(eq(minioUrl), any(Path.class));
        verify(minio, never()).internalReadableSource(anyString());
        assertThat(Files.exists(workDirRef.get())).isFalse();
    }

    @Test
    void localVideoIsUsedDirectlyWithoutDownloading(@TempDir Path tempDir) throws Exception {
        Path localVideo = Files.writeString(tempDir.resolve("local-course.mp4"), "local-bytes");
        SegmentedTranscriptionService transcription = mock(SegmentedTranscriptionService.class);
        OcrUtils ocr = mock(OcrUtils.class);
        MinioUtils minio = mock(MinioUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);

        when(minio.isManagedFile(localVideo.toString())).thenReturn(false);
        when(minio.internalReadableSource(localVideo.toString())).thenReturn(localVideo.toString());
        when(transcription.transcribe(eq(localVideo.toString()), any(Path.class), eq("trace-local")))
                .thenReturn(List.of(new TranscriptSegment(0L, 4_000L, "本地视频语音")));
        doAnswer(call -> null).when(ffmpeg).extractKeyFrames(eq(localVideo.toString()), any(Path.class), any());

        VideoContextService service = new VideoContextService(
                transcription, ocr, minio,
                newExecutor("ASR-", 1), newExecutor("OCR-", 1), newExecutor("OCR-Frame-", 2),
                ffmpeg, telemetry);

        VideoContext context = service.build(localVideo.toString(), "目标", "trace-local");

        assertThat(context.segments()).singleElement()
                .extracting(VideoContext.VideoSegment::transcript)
                .isEqualTo("本地视频语音");
        verify(minio, never()).downloadManagedFile(anyString(), any(Path.class));
        verify(minio, times(1)).internalReadableSource(localVideo.toString());
        assertThat(Files.exists(localVideo)).isTrue();
    }

    @Test
    void rejectsReusingParentOcrExecutorForFrameTasks() {
        ThreadPoolTaskExecutor parentOcr = newExecutor("OCR-", 1);
        assertThatThrownBy(() -> new VideoContextService(
                mock(SegmentedTranscriptionService.class),
                mock(OcrUtils.class),
                mock(MinioUtils.class),
                newExecutor("ASR-", 1),
                parentOcr,
                parentOcr,
                mock(FfmpegUtils.class),
                mock(AgentTelemetry.class)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ocrFrameExecutor");
    }

    @Test
    void runsBoundedConcurrentOcrWithoutDeadlockAndPreservesOrderAndTelemetry() throws Exception {
        SegmentedTranscriptionService transcription = mock(SegmentedTranscriptionService.class);
        OcrUtils ocr = mock(OcrUtils.class);
        MinioUtils minio = mock(MinioUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);

        String videoPath = "/tmp/lecture.mp4";
        when(minio.isManagedFile(videoPath)).thenReturn(false);
        when(minio.internalReadableSource(videoPath)).thenReturn(videoPath);
        when(transcription.transcribe(eq(videoPath), any(Path.class), eq("trace-conc"))).thenReturn(List.of());

        // 7 帧中第 4 帧与第 3 帧完全相同，应被去重后剩下 6 帧。
        int[] patterns = { 0, 1, 2, 2, 3, 4, 5 };
        doAnswer(call -> {
            Path frameDir = ((Path) call.getArgument(1)).getParent();
            @SuppressWarnings("unchecked")
            Consumer<String> lineConsumer = call.getArgument(2);
            for (int i = 0; i < patterns.length; i++) {
                writeDistinctFrame(frameDir.resolve(String.format("frame_%06d.jpg", i + 1)), patterns[i]);
                lineConsumer.accept(String.format("[Parsed_showinfo_1] n:%d pts_time:%d.000", i, (i + 1) * 10));
            }
            return null;
        }).when(ffmpeg).extractKeyFrames(eq(videoPath), any(Path.class), any());

        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxConcurrency = new AtomicInteger();
        CountDownLatch overlapReached = new CountDownLatch(2);
        when(ocr.recognize(any(File.class))).thenAnswer(call -> {
            File file = call.getArgument(0);
            int current = active.incrementAndGet();
            maxConcurrency.accumulateAndGet(current, Math::max);
            overlapReached.countDown();
            try {
                overlapReached.await(2, TimeUnit.SECONDS);
                // 故意让靠前的帧耗时更长，验证乱序完成后仍严格按原始时间排序。
                int seq = Integer.parseInt(file.getName().replaceAll("\\D+", ""));
                Thread.sleep((8 - seq) * 25L);
                return "ocr-" + seq;
            } finally {
                active.decrementAndGet();
            }
        });
        when(minio.uploadLocalFile(any(File.class), anyString(), eq("evidence-frames")))
                .thenAnswer(call -> "http://minio:9000/media/evidence-frames/" + call.getArgument(1));

        // 父 ocrExecutor 故意只有 1 个线程，证明子任务独立池不会与父任务死锁。
        VideoContextService service = new VideoContextService(
                transcription, ocr, minio,
                newExecutor("ASR-", 1), newExecutor("OCR-Parent-", 1), newExecutor("OCR-Frame-", 3),
                ffmpeg, telemetry);

        VideoContext context = service.build(videoPath, "梳理要点", "trace-conc");

        assertThat(maxConcurrency.get()).isBetween(2, 3);
        assertThat(context.segments())
                .extracting(VideoContext.VideoSegment::startMs)
                .containsExactly(10_000L, 20_000L, 30_000L, 50_000L, 60_000L, 70_000L);
        assertThat(context.segments())
                .flatExtracting(VideoContext.VideoSegment::ocrTexts)
                .containsExactly("ocr-1", "ocr-2", "ocr-3", "ocr-5", "ocr-6", "ocr-7");
        assertThat(context.segments())
                .flatExtracting(VideoContext.VideoSegment::evidenceFrames)
                .containsExactly(
                        "http://minio:9000/media/evidence-frames/frame_000001.jpg",
                        "http://minio:9000/media/evidence-frames/frame_000002.jpg",
                        "http://minio:9000/media/evidence-frames/frame_000003.jpg",
                        "http://minio:9000/media/evidence-frames/frame_000005.jpg",
                        "http://minio:9000/media/evidence-frames/frame_000006.jpg",
                        "http://minio:9000/media/evidence-frames/frame_000007.jpg");
        verify(telemetry, times(6)).increment("trace-conc", "ocrCalls", 1);
        verify(telemetry, never()).increment("trace-conc", "ocrFrameFailures", 1);
        verify(telemetry, never()).increment("trace-conc", "frameUploadFailures", 1);
    }

    @Test
    void handlesFrameOcrFailureAndUploadFallbackWithoutLeakingTempPath() throws Exception {
        String minioUrl = "http://minio:9000/media/videos/cs.mp4";
        SegmentedTranscriptionService transcription = mock(SegmentedTranscriptionService.class);
        OcrUtils ocr = mock(OcrUtils.class);
        MinioUtils minio = mock(MinioUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);

        when(minio.isManagedFile(minioUrl)).thenReturn(true);
        when(minio.downloadManagedFile(eq(minioUrl), any(Path.class)))
                .thenAnswer(call -> Files.writeString(((Path) call.getArgument(1)).resolve("source.mp4"), "bytes"));
        when(transcription.transcribe(anyString(), any(Path.class), eq("trace-err"))).thenReturn(List.of());
        doAnswer(call -> {
            Path frameDir = ((Path) call.getArgument(1)).getParent();
            @SuppressWarnings("unchecked")
            Consumer<String> lineConsumer = call.getArgument(2);
            for (int i = 0; i < 3; i++) {
                writeDistinctFrame(frameDir.resolve(String.format("frame_%06d.jpg", i + 1)), i);
                lineConsumer.accept(String.format("[Parsed_showinfo_1] n:%d pts_time:%d.000", i, (i + 1) * 10));
            }
            return null;
        }).when(ffmpeg).extractKeyFrames(anyString(), any(Path.class), any());

        when(ocr.recognize(any(File.class))).thenAnswer(call -> {
            String name = ((File) call.getArgument(0)).getName();
            if (name.equals("frame_000002.jpg")) throw new IllegalStateException("tesseract failed");
            return "text-" + name;
        });
        when(minio.uploadLocalFile(any(File.class), eq("frame_000001.jpg"), eq("evidence-frames")))
                .thenReturn("http://minio:9000/media/evidence-frames/f1.jpg");
        when(minio.uploadLocalFile(any(File.class), eq("frame_000003.jpg"), eq("evidence-frames")))
                .thenThrow(new IOException("upload timeout"));

        VideoContextService service = new VideoContextService(
                transcription, ocr, minio,
                newExecutor("ASR-", 1), newExecutor("OCR-", 1), newExecutor("OCR-Frame-", 2),
                ffmpeg, telemetry);

        VideoContext context = service.build(minioUrl, "容错验证", "trace-err");

        assertThat(context.segments())
                .extracting(VideoContext.VideoSegment::startMs)
                .containsExactly(10_000L, 30_000L);
        assertThat(context.segments().get(0).evidenceFrames())
                .containsExactly("http://minio:9000/media/evidence-frames/f1.jpg");
        // 上传失败回退必须使用原始视频地址，不能暴露临时工作目录中的本地文件路径。
        assertThat(context.segments().get(1).evidenceFrames())
                .containsExactly(minioUrl + "#timestampMs=30000");
        verify(telemetry, times(3)).increment("trace-err", "ocrCalls", 1);
        verify(telemetry, times(1)).increment("trace-err", "ocrFrameFailures", 1);
        verify(telemetry, times(1)).increment("trace-err", "frameUploadFailures", 1);
    }

    @Test
    void cancellationInterruptsRunningFrameWorkersAndCleansUpUploadedFramesAndWorkDir() throws Exception {
        String minioUrl = "http://minio:9000/media/videos/cancel.mp4";
        String uploadedFrameUrl = "http://minio:9000/media/evidence-frames/f1.jpg";
        SegmentedTranscriptionService transcription = mock(SegmentedTranscriptionService.class);
        OcrUtils ocr = mock(OcrUtils.class);
        MinioUtils minio = mock(MinioUtils.class);
        FfmpegUtils ffmpeg = mock(FfmpegUtils.class);
        AgentTelemetry telemetry = mock(AgentTelemetry.class);

        AtomicReference<Path> workDirRef = new AtomicReference<>();
        CountDownLatch firstUploaded = new CountDownLatch(1);
        CountDownLatch workerBlocked = new CountDownLatch(2);
        CountDownLatch workerInterrupted = new CountDownLatch(2);
        CountDownLatch neverFinish = new CountDownLatch(1);

        when(minio.isManagedFile(minioUrl)).thenReturn(true);
        when(minio.isManagedFile(uploadedFrameUrl, "evidence-frames")).thenReturn(true);
        when(minio.downloadManagedFile(eq(minioUrl), any(Path.class))).thenAnswer(call -> {
            Path workDir = call.getArgument(1);
            workDirRef.set(workDir);
            return Files.writeString(workDir.resolve("source.mp4"), "video");
        });
        when(transcription.transcribe(anyString(), any(Path.class), eq("trace-cancel"))).thenAnswer(call -> {
            neverFinish.await();
            return List.of();
        });
        doAnswer(call -> {
            Path frameDir = ((Path) call.getArgument(1)).getParent();
            @SuppressWarnings("unchecked")
            Consumer<String> lineConsumer = call.getArgument(2);
            for (int i = 0; i < 4; i++) {
                writeDistinctFrame(frameDir.resolve(String.format("frame_%06d.jpg", i + 1)), i);
                lineConsumer.accept(String.format("[Parsed_showinfo_1] n:%d pts_time:%d.000", i, (i + 1) * 10));
            }
            return null;
        }).when(ffmpeg).extractKeyFrames(anyString(), any(Path.class), any());

        when(ocr.recognize(any(File.class))).thenAnswer(call -> {
            String name = ((File) call.getArgument(0)).getName();
            if (name.equals("frame_000001.jpg")) {
                return "frame-1-text";
            }
            workerBlocked.countDown();
            try {
                neverFinish.await();
                return "unreachable";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                workerInterrupted.countDown();
                throw new IllegalStateException("OCR execution interrupted", e);
            }
        });
        when(minio.uploadLocalFile(any(File.class), eq("frame_000001.jpg"), eq("evidence-frames")))
                .thenAnswer(call -> {
                    firstUploaded.countDown();
                    return uploadedFrameUrl;
                });

        VideoContextService service = new VideoContextService(
                transcription, ocr, minio,
                newExecutor("ASR-", 1), newExecutor("OCR-", 1), newExecutor("OCR-Frame-", 2),
                ffmpeg, telemetry);

        AtomicReference<Throwable> buildError = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                service.build(minioUrl, "取消测试", "trace-cancel");
            } catch (Throwable error) {
                buildError.set(error);
            }
        });
        caller.start();

        assertThat(firstUploaded.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerBlocked.await(5, TimeUnit.SECONDS)).isTrue();

        caller.interrupt();
        caller.join(5_000);

        assertThat(caller.isAlive()).isFalse();
        assertThat(buildError.get()).isInstanceOf(IllegalStateException.class);
        assertThat(workerInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
        verify(minio, times(1)).removeFile(uploadedFrameUrl);
        assertThat(Files.exists(workDirRef.get())).isFalse();
        verify(telemetry, never()).increment("trace-cancel", "ocrFrameFailures", 1);
    }

    private ThreadPoolTaskExecutor newExecutor(String prefix, int size) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(size);
        executor.setMaxPoolSize(size);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix(prefix);
        executor.initialize();
        executors.add(executor);
        return executor;
    }

    private void writeDistinctFrame(Path target, int patternRow) throws IOException {
        BufferedImage image = new BufferedImage(9, 8, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 9; x++) {
                int gray = y == patternRow ? (255 - x * 30) : (15 + x * 30);
                int rgb = (0xFF << 24) | (gray << 16) | (gray << 8) | gray;
                image.setRGB(x, y, rgb);
            }
        }
        ImageIO.write(image, "png", target.toFile());
    }
}
