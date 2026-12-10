package com.slizm.trans.infrastructure.http;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelectionHttpServerTest {
    /**
     * 全类共享一个客户端：每个测试方法各建 HttpClient 会留下大量 TIME_WAIT
     * 套接字，Windows 上偶发"bind: No buffer space available"（临时端口/缓冲耗尽）。
     */
    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
    private final List<String> received = new CopyOnWriteArrayList<>();

    @Test
    void acceptsPostedText() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            HttpResponse<String> response = post(server.getPort(), "/selection", "hello world", null);

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("accepted"));
            assertEquals(List.of("hello world"), received);
        }
    }

    @Test
    void preservesSelectedWhitespace() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            post(server.getPort(), "/selection", "  padded text\n", null);

            assertEquals(List.of("  padded text\n"), received);
        }
    }

    @Test
    void rejectsNonPostMethods() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + server.getPort() + "/selection")).GET().build();
            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(405, response.statusCode());
            assertTrue(received.isEmpty());
        }
    }

    @Test
    void rejectsUnknownPaths() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            HttpResponse<String> response = post(server.getPort(), "/other", "text", null);

            assertEquals(404, response.statusCode());
            assertTrue(received.isEmpty());
        }
    }

    @Test
    void rejectsEmptyBody() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            HttpResponse<String> response = post(server.getPort(), "/selection", "   ", null);

            assertEquals(400, response.statusCode());
            assertTrue(received.isEmpty());
        }
    }

    @Test
    void rejectsOversizedBody() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            String huge = "x".repeat(SelectionHttpServer.MAX_BODY_BYTES + 1);
            HttpResponse<String> response = post(server.getPort(), "/selection", huge, null);

            assertEquals(413, response.statusCode());
            assertTrue(received.isEmpty());
        }
    }

    @Test
    void enforcesTokenWhenConfigured() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "secret-token")) {
            HttpResponse<String> withoutToken = post(server.getPort(), "/selection", "text", null);
            assertEquals(403, withoutToken.statusCode());

            HttpResponse<String> wrongToken = post(server.getPort(), "/selection", "text", "wrong");
            assertEquals(403, wrongToken.statusCode());

            HttpResponse<String> withToken = post(server.getPort(), "/selection", "text", "secret-token");
            assertEquals(200, withToken.statusCode());
            assertEquals(List.of("text"), received);
        }
    }

    @Test
    void tokenEmptyMeansNoAuthRequired() throws Exception {
        try (SelectionHttpServer server = SelectionHttpServer.start(0, received::add, () -> "")) {
            HttpResponse<String> response = post(server.getPort(), "/selection", "text", null);

            assertEquals(200, response.statusCode());
        }
    }

    private HttpResponse<String> post(int port, String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (token != null) {
            builder.header(SelectionHttpServer.TOKEN_HEADER, token);
        }
        return HTTP_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
