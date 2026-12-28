package com.folio.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
public class AliyunAsrUtils {

    private static final Logger log = LoggerFactory.getLogger(AliyunAsrUtils.class);
    private static final int MAX_ATTEMPTS = 3;

    private final String apiKey;
    private final String transcriptionUrl;
    private final String model;
    private final ObjectMapper objectMapper;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.MINUTES)
            .writeTimeout(3, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build();

    public AliyunAsrUtils(@Value("${ai.asr.api-key:}") String apiKey,
                          @Value("${ai.asr.url:http://127.0.0.1:17868/v1/audio/transcriptions}") String transcriptionUrl,
                          @Value("${ai.asr.model:sensevoice}") String model,
                          ObjectMapper objectMapper) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.objectMapper = objectMapper;
        this.transcriptionUrl = transcriptionUrl == null ? "" : transcriptionUrl.trim();
        this.model = model == null ? "" : model.trim();
    }

    /** 一句转写及其在当前音频文件内的起止时间。endSeconds 不大于 startSeconds 时表示接口没给时间。 */
    public record TimedText(double startSeconds, double endSeconds, String text) {
        public TimedText {
            text = text == null ? "" : text.trim();
        }

        public boolean hasTiming() {
            return endSeconds > startSeconds;
        }
    }

    public String audioToText(String filePath) {
        return transcribeWithRetry(filePath).stream()
                .map(TimedText::text)
                .filter(part -> !part.isBlank())
                .reduce((left, right) -> left + right)
                .orElse("");
    }

    public List<TimedText> transcribeWithRetry(String filePath) {
        File file = new File(filePath);
        // 这里的音频是本流水线上一步用 ffmpeg 切出来的，缺失属于「意外状态」而非「调用方参数错误」，
        // 重跑流水线可以重新生成，因此用 IllegalStateException 保持它可重试，
        // 不要和下面表示「请求本身不合法、重试无意义」的 IllegalArgumentException 混用。
        if (!file.isFile()) throw new IllegalStateException("ASR audio file does not exist");

        Exception lastError = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            try {
                return transcribe(file);
            } catch (IOException e) {
                lastError = e;
                log.warn("asr_attempt_failed attempt={} file={}", attempt + 1, file.getName(), e);
                if (attempt < MAX_ATTEMPTS - 1) waitBeforeRetry(attempt);
            }
        }
        throw new IllegalStateException("ASR 调用失败，已达到最大重试次数", lastError);
    }

    public List<TimedText> transcribe(File file) throws IOException {
        if (file == null || !file.isFile()) throw new IllegalStateException("ASR audio file does not exist");
        try {
            return parseTranscription(objectMapper.readTree(post(file, true)));
        } catch (IllegalArgumentException rejected) {
            // 部分模型不接受 verbose_json，退回只拿整段文本，由调用方按切片起点定位。
            if (rejected.getMessage() == null || !rejected.getMessage().contains("HTTP 400")) throw rejected;
            log.info("asr_verbose_json_rejected file={}, fallback to plain text", file.getName());
            return parseTranscription(objectMapper.readTree(post(file, false)));
        }
    }

    public static List<TimedText> parseTranscription(JsonNode root) {
        // 服务明确给出空文本或空分段表示这段没有语音，不能让静音片段永远触发补跑。
        if (root == null || root.hasNonNull("error")
                || (!root.path("text").isTextual() && !root.path("segments").isArray())) {
            throw new IllegalStateException("ASR 响应缺少转写结果");
        }
        List<TimedText> timed = new ArrayList<>();
        JsonNode segments = root.path("segments");
        if (segments.isArray()) {
            for (JsonNode segment : segments) {
                String text = segment.path("text").asText("").trim();
                if (text.isEmpty()) continue;
                double start = segment.path("start").asDouble(0);
                double end = segment.path("end").asDouble(start);
                timed.add(new TimedText(start, end, text));
            }
        }
        if (!timed.isEmpty()) return timed;
        String text = root.path("text").asText("").trim();
        return text.isEmpty() ? List.of() : List.of(new TimedText(0, 0, text));
    }

    private String post(File file, boolean verbose) throws IOException {
        RequestBody requestBody = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", file.getName(),
                        RequestBody.create(file, MediaType.parse("application/octet-stream")))
                .addFormDataPart("model", model)
                .addFormDataPart("response_format", verbose ? "verbose_json" : "json")
                .build();
        Request.Builder requestBuilder = new Request.Builder()
                .url(transcriptionUrl)
                .post(requestBody);
        if (!apiKey.isEmpty()) {
            requestBuilder.addHeader("Authorization", "Bearer " + apiKey);
        }
        Request request = requestBuilder.build();

        try (Response response = client.newCall(request).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            if (response.isSuccessful()) return body;
            if (response.code() == 429 || response.code() >= 500) {
                throw new RetryableAsrException("ASR transient HTTP " + response.code());
            }
            // 非 429/5xx 的失败源于请求本身（参数、鉴权、音频格式不支持），重投多少次都不会变好。
            // 用 IllegalArgumentException 让上层能识别为「不可重试」，避免整条流水线空转重试。
            throw new IllegalArgumentException("ASR request rejected with HTTP " + response.code());
        }
    }

    private void waitBeforeRetry(int attempt) {
        try {
            Thread.sleep(1_000L << attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ASR retry interrupted", e);
        }
    }

    private static class RetryableAsrException extends IOException {
        private RetryableAsrException(String message) {
            super(message);
        }
    }
}
