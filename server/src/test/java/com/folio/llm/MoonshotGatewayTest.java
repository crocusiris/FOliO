package com.folio.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoonshotGatewayTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String FAKE_API_KEY = "test-api-key";
    private static final long TIMEOUT_SECONDS = 10L;

    @Test
    void buildChatModelSetsKimiK26InstantThinkingDisabledAndTemperature() throws Exception {
        try (MockOpenAiServer server = new MockOpenAiServer(
                "application/json; charset=utf-8",
                mockChatCompletionJson("kimi-k2.6"))) {
            OpenAiChatModel model = LlmGateway.buildChatModel(
                    FAKE_API_KEY, server.baseUrl(), "kimi-k2.6", TIMEOUT_SECONDS);

            ChatResponse response = model.chat(pingRequest());

            assertNotNull(response);
            assertEquals("ok", response.aiMessage().text());
            assertEquals("POST", server.lastMethod());
            assertEquals("/v1/chat/completions", server.lastPath());
            assertEquals("Bearer " + FAKE_API_KEY, server.lastAuthorization());

            JsonNode body = server.lastBodyJson();
            assertEquals("kimi-k2.6", body.path("model").asText());
            assertEquals("disabled", body.path("thinking").path("type").asText());
            assertTrue(body.hasNonNull("temperature"));
            assertEquals(0.6, body.get("temperature").asDouble(), 1e-9);
        }
    }

    @Test
    void buildStreamingChatModelSetsKimiK26InstantThinkingDisabledAndTemperature() throws Exception {
        try (MockOpenAiServer server = new MockOpenAiServer(
                "text/event-stream; charset=utf-8",
                mockStreamingSse("kimi-k2.6"))) {
            OpenAiStreamingChatModel model = LlmGateway.buildStreamingChatModel(
                    FAKE_API_KEY, server.baseUrl(), "kimi-k2.6", TIMEOUT_SECONDS);

            List<String> tokens = new CopyOnWriteArrayList<>();
            ChatResponse response = streamPing(model, tokens);

            assertNotNull(response);
            assertEquals(List.of("hel", "lo"), tokens);
            assertEquals("hello", response.aiMessage().text());
            assertEquals("POST", server.lastMethod());
            assertEquals("/v1/chat/completions", server.lastPath());
            assertEquals("Bearer " + FAKE_API_KEY, server.lastAuthorization());

            JsonNode body = server.lastBodyJson();
            assertEquals("kimi-k2.6", body.path("model").asText());
            assertTrue(body.path("stream").asBoolean());
            assertEquals("disabled", body.path("thinking").path("type").asText());
            assertTrue(body.hasNonNull("temperature"));
            assertEquals(0.6, body.get("temperature").asDouble(), 1e-9);
        }
    }

    @Test
    void buildChatModelDoesNotForceThinkingOrTemperatureForOtherModels() throws Exception {
        try (MockOpenAiServer server = new MockOpenAiServer(
                "application/json; charset=utf-8",
                mockChatCompletionJson("gpt-4o-mini"))) {
            OpenAiChatModel model = LlmGateway.buildChatModel(
                    FAKE_API_KEY, server.baseUrl(), "gpt-4o-mini", TIMEOUT_SECONDS);

            ChatResponse response = model.chat(pingRequest());

            assertNotNull(response);
            assertEquals("ok", response.aiMessage().text());

            JsonNode body = server.lastBodyJson();
            assertEquals("gpt-4o-mini", body.path("model").asText());
            assertFalse(body.hasNonNull("thinking"));
            assertFalse(body.hasNonNull("temperature"));
        }
    }

    @Test
    void buildStreamingChatModelDoesNotForceThinkingOrTemperatureForOtherModels() throws Exception {
        try (MockOpenAiServer server = new MockOpenAiServer(
                "text/event-stream; charset=utf-8",
                mockStreamingSse("kimi-k2-0905-preview"))) {
            OpenAiStreamingChatModel model = LlmGateway.buildStreamingChatModel(
                    FAKE_API_KEY, server.baseUrl(), "kimi-k2-0905-preview", TIMEOUT_SECONDS);

            List<String> tokens = new CopyOnWriteArrayList<>();
            ChatResponse response = streamPing(model, tokens);

            assertNotNull(response);
            assertEquals(List.of("hel", "lo"), tokens);
            assertEquals("hello", response.aiMessage().text());

            JsonNode body = server.lastBodyJson();
            assertEquals("kimi-k2-0905-preview", body.path("model").asText());
            assertTrue(body.path("stream").asBoolean());
            assertFalse(body.hasNonNull("thinking"));
            assertFalse(body.hasNonNull("temperature"));
        }
    }

    @Test
    void isKimiK26MatchesModelVariantsAndExcludesOtherModels() {
        assertTrue(LlmGateway.isKimiK26("kimi-k2.6"));
        assertTrue(LlmGateway.isKimiK26(" moonshot/Kimi-K2.6 "));
        assertTrue(LlmGateway.isKimiK26("kimi-k2.6-preview"));
        assertTrue(LlmGateway.isKimiK26("kimi-k2.6_instant"));
        assertTrue(LlmGateway.isKimiK26("kimi-k2.6:latest"));

        assertFalse(LlmGateway.isKimiK26(null));
        assertFalse(LlmGateway.isKimiK26(""));
        assertFalse(LlmGateway.isKimiK26("kimi-k2.60"));
        assertFalse(LlmGateway.isKimiK26("kimi-k2-0905-preview"));
        assertFalse(LlmGateway.isKimiK26("gpt-4o-mini"));
    }

    private static ChatRequest pingRequest() {
        return ChatRequest.builder()
                .messages(List.of(UserMessage.from("ping")))
                .build();
    }

    private static ChatResponse streamPing(OpenAiStreamingChatModel model, List<String> tokens) throws Exception {
        CompletableFuture<ChatResponse> future = new CompletableFuture<>();
        model.chat(pingRequest(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                tokens.add(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                future.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                future.completeExceptionally(error);
            }
        });
        return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static String mockChatCompletionJson(String model) {
        return """
                {
                  "id": "chatcmpl-test",
                  "object": "chat.completion",
                  "created": 1700000000,
                  "model": "%s",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": "ok"
                      },
                      "finish_reason": "stop"
                    }
                  ],
                  "usage": {
                    "prompt_tokens": 5,
                    "completion_tokens": 2,
                    "total_tokens": 7
                  }
                }
                """.formatted(model);
    }

    private static String mockStreamingSse(String model) {
        return "data: {\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                + "\"model\":\"" + model + "\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"hel\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                + "\"model\":\"" + model + "\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"lo\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                + "\"model\":\"" + model + "\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n";
    }

    private static final class MockOpenAiServer implements AutoCloseable {

        private final HttpServer server;
        private final AtomicReference<String> lastMethod = new AtomicReference<>();
        private final AtomicReference<String> lastPath = new AtomicReference<>();
        private final AtomicReference<String> lastAuthorization = new AtomicReference<>();
        private final AtomicReference<String> lastBody = new AtomicReference<>();

        private MockOpenAiServer(String contentType, String responseBody) throws IOException {
            byte[] responseBytes = responseBody.getBytes(StandardCharsets.UTF_8);
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/v1/chat/completions", exchange -> {
                try {
                    lastMethod.set(exchange.getRequestMethod());
                    lastPath.set(exchange.getRequestURI().getPath());
                    lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    try (InputStream in = exchange.getRequestBody()) {
                        lastBody.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                    exchange.getResponseHeaders().set("Content-Type", contentType);
                    exchange.sendResponseHeaders(200, responseBytes.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(responseBytes);
                    }
                } finally {
                    exchange.close();
                }
            });
            this.server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        }

        String lastMethod() {
            return lastMethod.get();
        }

        String lastPath() {
            return lastPath.get();
        }

        String lastAuthorization() {
            return lastAuthorization.get();
        }

        JsonNode lastBodyJson() throws IOException {
            String raw = lastBody.get();
            assertNotNull(raw, "Expected mock OpenAI server to capture a request body");
            return OBJECT_MAPPER.readTree(raw);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
