package com.folio.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class OcrUtils {

    private static final Logger log = LoggerFactory.getLogger(OcrUtils.class);

    private final String ocrCommand;

    public OcrUtils(@Value("${tool.ocr.command:tesseract}") String ocrCommand) {
        this.ocrCommand = ocrCommand;
    }

    public String recognize(File image) {
        if (image == null || !image.isFile()) throw new IllegalArgumentException("OCR image does not exist");
        Process process = null;
        Path output = null;
        Path diagnostics = null;
        try {
            output = Files.createTempFile("folio-ocr-", ".txt");
            diagnostics = Files.createTempFile("folio-ocr-", ".log");
            // stderr 必须单独接收：tesseract 会往 stderr 打 "Estimating resolution as ..." 之类的诊断，
            // 合并进 stdout 会被当成画面文字写进证据。
            ProcessBuilder builder = new ProcessBuilder(
                    ocrCommand, image.getAbsolutePath(), "stdout", "-l", "chi_sim+eng")
                    .redirectOutput(output.toFile())
                    .redirectError(diagnostics.toFile());
            // 多帧并发运行 tesseract 时，默认 OpenMP 多线程容易争抢 CPU 并放大内存峰值；
            // 未显式指定时默认按单线程执行，保持 OCR 精度不变且更适配 4GB 内存环境。
            Map<String, String> env = builder.environment();
            String ompThreads = env.get("OMP_THREAD_LIMIT");
            if (ompThreads == null || ompThreads.isBlank()) {
                env.put("OMP_THREAD_LIMIT", "1");
            }
            process = builder.start();
            if (!process.waitFor(2, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IllegalStateException("OCR execution timed out");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("OCR process failed with exit code " + process.exitValue()
                        + ": " + Files.readString(diagnostics, StandardCharsets.UTF_8).trim());
            }
            return Files.readString(output, StandardCharsets.UTF_8).trim();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("OCR execution interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("OCR failed for " + image.getName(), e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                boolean interrupted = Thread.interrupted();
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
            for (Path temp : new Path[] { output, diagnostics }) {
                if (temp == null) continue;
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception e) {
                    log.warn("ocr_output_cleanup_failed path={}", temp, e);
                }
            }
        }
    }
}
