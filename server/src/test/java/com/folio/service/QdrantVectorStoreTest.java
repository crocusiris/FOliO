package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class QdrantVectorStoreTest {

    @Test
    void deleteMediaTreatsMissingCollection404AsCleanNoOp() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/collections/video_chunks/points/delete", exchange -> {
            calls.incrementAndGet();
            byte[] body = "{\"status\":{\"error\":\"Not found: Collection `video_chunks` doesn't exist!\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            QdrantVectorStore store = new QdrantVectorStore(
                    true,
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "test-key",
                    "video_chunks",
                    new ObjectMapper());
            assertDoesNotThrow(() -> store.deleteMedia(1L));
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }
}
