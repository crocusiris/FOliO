package com.folio.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration
@EnableAsync
public class ThreadPoolConfig {

    // 链接拉取与转码独立限并发，不排队占用请求或挤占分析线程。
    @Bean("videoImportExecutor")
    public ThreadPoolTaskExecutor videoImportExecutor() {
        var imports = executor("Video-Import-", 2, 2, 0);
        imports.setWaitForTasksToCompleteOnShutdown(false);
        return imports;
    }

    @Bean("aiTaskExecutor")
    public ThreadPoolTaskExecutor aiTaskExecutor() {
        return executor("AI-Thread-", 4, 8, 100);
    }

    @Bean("asrExecutor")
    public ThreadPoolTaskExecutor asrExecutor() {
        return executor("ASR-Thread-", 4, 8, 50);
    }

    @Bean("ocrExecutor")
    public ThreadPoolTaskExecutor ocrExecutor() {
        int cores = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
        return executor("OCR-Thread-", cores, cores, 20);
    }

    // 独立于 ocrExecutor 的有界子任务池，专门承接去重帧的并发 OCR 与上传，
    // 防止父分支占满 ocrExecutor 时子任务回投同池导致死锁，同时在 4GB 内存下限制全局并发峰值。
    @Bean("ocrFrameExecutor")
    public ThreadPoolTaskExecutor ocrFrameExecutor(
            @Value("${tool.ocr.concurrency:3}") int concurrency) {
        int bounded = Math.max(1, Math.min(3, concurrency));
        return executor("OCR-Frame-", bounded, bounded, 256);
    }

    @Bean("modelCallExecutor")
    public ThreadPoolTaskExecutor modelCallExecutor() {
        return executor("LLM-Thread-", 4, 8, 20);
    }

    private ThreadPoolTaskExecutor executor(String prefix, int coreSize, int maxSize, int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix(prefix);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }
}
