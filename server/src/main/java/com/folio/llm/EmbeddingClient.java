package com.folio.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** OpenAI 兼容的 Embedding 接口客户端（默认本地 bge-small-zh-v1.5，无密钥时不携带 Authorization 头）。 */
@Component
public class EmbeddingClient {

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final ObjectMapper objectMapper;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build();

    public EmbeddingClient(@Value("${ai.embedding.api-key:}") String apiKey,
                           @Value("${ai.embedding.base-url:http://127.0.0.1:17868/v1}") String baseUrl,
                           @Value("${ai.embedding.model:bge-small-zh-v1.5}") String model,
                           ObjectMapper objectMapper) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.model = model == null ? "" : model.trim();
        this.objectMapper = objectMapper;
    }

    public List<Double> embed(String text) {
        if (text == null || text.isBlank()) return List.of();
        try {
            String requestJson = objectMapper.writeValueAsString(Map.of("model", model, "input", text));
            Request.Builder requestBuilder = new Request.Builder()
                    .url(baseUrl + "/embeddings")
                    .post(RequestBody.create(requestJson, MediaType.parse("application/json; charset=utf-8")));
            if (!apiKey.isEmpty()) {
                requestBuilder.addHeader("Authorization", "Bearer " + apiKey);
            }
            Request request = requestBuilder.build();

            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new IllegalStateException("Embedding API failed: " + response.code());
                }
                JsonNode data = objectMapper.readTree(response.body().string()).path("data");
                if (!data.isArray() || data.isEmpty()) throw new IllegalStateException("Embedding data is empty");
                JsonNode values = data.get(0).path("embedding");
                if (!values.isArray() || values.isEmpty()) throw new IllegalStateException("Embedding vector is empty");
                List<Double> embedding = new ArrayList<>(values.size());
                values.forEach(value -> embedding.add(value.asDouble()));
                return embedding;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Embedding 生成失败", e);
        }
    }
}
