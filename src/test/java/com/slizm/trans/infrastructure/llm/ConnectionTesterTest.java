package com.slizm.trans.infrastructure.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectionTesterTest {
    private HttpServer server;
    private final List<HttpRequestRecord> requests = new CopyOnWriteArrayList<>();
    /** 每个测试用例自行设置 /models 的响应。 */
    private volatile StubResponse modelsResponse = new StubResponse(200, "{\"data\":[]}");

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/v1/models", this::handleModels);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handleModels(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        requests.add(new HttpRequestRecord(exchange.getRequestURI().getPath(), authorization));
        byte[] payload = modelsResponse.body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(modelsResponse.status, payload.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(payload);
        }
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @Test
    void fetchModelsParsesStandardDataArray() throws Exception {
        modelsResponse = new StubResponse(200,
                "{\"object\":\"list\",\"data\":[{\"id\":\"gpt-4o\"},{\"id\":\"gpt-4o-mini\"},{\"id\":\"o1-preview\"}]}");

        List<String> models = new ConnectionTester().fetchModels(baseUrl(), "sk-test").get(5, TimeUnit.SECONDS);

        assertEquals(List.of("gpt-4o", "gpt-4o-mini", "o1-preview"), models);
        assertEquals("/v1/models", requests.get(0).path());
        assertEquals("Bearer sk-test", requests.get(0).authorization());
    }

    @Test
    void fetchModelsSortsAndDeduplicates() throws Exception {
        modelsResponse = new StubResponse(200,
                "{\"data\":[{\"id\":\"b-model\"},{\"id\":\"a-model\"},{\"id\":\"b-model\"}]}");

        List<String> models = new ConnectionTester().fetchModels(baseUrl(), "sk-test").get(5, TimeUnit.SECONDS);

        assertEquals(List.of("a-model", "b-model"), models);
    }

    @Test
    void fetchModelsAcceptsBareArrayAndSkipsMissingIds() throws Exception {
        modelsResponse = new StubResponse(200, "[{\"id\":\"model-x\"},{\"object\":\"chat.model\"}]");

        List<String> models = new ConnectionTester().fetchModels(baseUrl(), "sk-test").get(5, TimeUnit.SECONDS);

        assertEquals(List.of("model-x"), models);
    }

    @Test
    void fetchModelsReturnsEmptyListForEmptyData() throws Exception {
        modelsResponse = new StubResponse(200, "{\"data\":[]}");

        List<String> models = new ConnectionTester().fetchModels(baseUrl(), "sk-test").get(5, TimeUnit.SECONDS);

        assertTrue(models.isEmpty());
    }

    @Test
    void fetchModelsReportsNonSuccessStatusWithBody() {
        modelsResponse = new StubResponse(401, "{\"error\":{\"message\":\"Incorrect API key\"}}");

        var future = new ConnectionTester().fetchModels(baseUrl(), "sk-wrong");

        var failure = assertFailure(future);
        assertTrue(failure.getMessage().contains("HTTP 401"), failure.getMessage());
        assertTrue(failure.getMessage().contains("Incorrect API key"), failure.getMessage());
    }

    @Test
    void fetchModelsFailsFastOnBlankInputs() {
        assertTrue(assertFailure(new ConnectionTester().fetchModels("  ", "sk")).getMessage().contains("API 地址"));
        assertTrue(assertFailure(new ConnectionTester().fetchModels(baseUrl(), " ")).getMessage().contains("API Key"));
    }

    @Test
    void parseModelIdsToleratesGarbage() {
        assertTrue(ConnectionTester.parseModelIds(null).isEmpty());
        assertTrue(ConnectionTester.parseModelIds("").isEmpty());
        assertTrue(ConnectionTester.parseModelIds("{not json").isEmpty());
        assertTrue(ConnectionTester.parseModelIds("{\"object\":\"list\"}").isEmpty());
    }

    private IllegalStateException assertFailure(java.util.concurrent.CompletableFuture<List<String>> future) {
        try {
            Object ignored = future.get(5, TimeUnit.SECONDS);
            throw new AssertionError("expected failure but got: " + ignored);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IllegalStateException illegal) {
                return illegal;
            }
            throw new AssertionError("unexpected failure type", cause);
        } catch (Exception e) {
            throw new AssertionError("unexpected exception", e);
        }
    }

    private record HttpRequestRecord(String path, String authorization) {
    }

    private record StubResponse(int status, String body) {
    }
}
