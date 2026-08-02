package com.slizm.trans.infrastructure.llm;

import com.slizm.trans.model.TranslationSettings;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

public class ConnectionTester {
    private final HttpClient httpClient;

    public ConnectionTester() {
        this(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build());
    }

    public ConnectionTester(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public CompletableFuture<String> test(TranslationSettings settings, String apiKey) {
        try {
            settings.validate();
            if (apiKey == null || apiKey.isBlank()) {
                return CompletableFuture.failedFuture(new IllegalStateException("API Key 未配置"));
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(settings.normalizedBaseUrl() + "/models"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + apiKey)
                    .GET()
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        int status = response.statusCode();
                        if (status >= 200 && status < 300) {
                            return "连接成功 (HTTP " + status + ")";
                        }
                        String body = response.body() == null ? "" : response.body().replaceAll("\\s+", " ").trim();
                        if (body.length() > 120) {
                            body = body.substring(0, 120) + "...";
                        }
                        throw new IllegalStateException("连接失败 (HTTP " + status + "): " + body);
                    });
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}