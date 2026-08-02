package com.slizm.trans.infrastructure.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.TranslationResult;
import com.slizm.trans.model.TranslationSettings;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationServiceTest {
    private HttpServer server;
    private String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] requestBytes = exchange.getRequestBody().readAllBytes();
            String requestBody = new String(requestBytes, StandardCharsets.UTF_8);
            JsonNode root = mapper.readTree(requestBody);
            assertEquals("gpt-test", root.path("model").asText());
            assertTrue(root.path("messages").isArray());

            String response = """
                    {
                      "model": "gpt-test",
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "你好，世界"
                          }
                        }
                      ]
                    }
                    """;
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.createContext("/v1/models", exchange -> {
            byte[] bytes = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void translatesWithOpenAiCompatibleApi() throws Exception {
        TranslationSettings settings = TranslationSettings.defaults();
        settings.setBaseURL(baseUrl);
        settings.setModelName("gpt-test");

        TranslationService service = new TranslationService(
                settings,
                "test-key",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                mapper);

        TranslationResult result = service.translate("Hello, world").get();
        assertEquals("Hello, world", result.getSourceText());
        assertEquals("你好，世界", result.getTranslatedText());
        assertEquals("gpt-test", result.getModelName());
    }

    @Test
    void connectionTesterSucceeds() throws Exception {
        TranslationSettings settings = TranslationSettings.defaults();
        settings.setBaseURL(baseUrl);
        ConnectionTester tester = new ConnectionTester(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        String message = tester.test(settings, "test-key").get();
        assertTrue(message.contains("连接成功"));
    }
}