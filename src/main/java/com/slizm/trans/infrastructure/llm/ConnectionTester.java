package com.slizm.trans.infrastructure.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.TranslationSettings;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

public class ConnectionTester {
    private static final ObjectMapper MAPPER = new ObjectMapper();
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
                            validateAdvertisedModel(response.body(), settings.getModelName());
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

    /**
     * 拉取 provider 的可用模型列表（OpenAI 风格 {@code GET /models}）。
     * 兼容三种响应形态：标准 {@code {"data":[{"id":...}]}}、裸数组 {@code [{"id":...}]}、
     * 缺失 id 字段的条目跳过。结果去重并按名称排序（大小写不敏感）。
     */
    public CompletableFuture<java.util.List<String>> fetchModels(String baseUrl, String apiKey) {
        try {
            if (baseUrl == null || baseUrl.isBlank()) {
                return CompletableFuture.failedFuture(new IllegalStateException("API 地址未填写"));
            }
            if (apiKey == null || apiKey.isBlank()) {
                return CompletableFuture.failedFuture(new IllegalStateException("API Key 未填写"));
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(normalizeBaseUrl(baseUrl) + "/models"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + apiKey)
                    .GET()
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        int status = response.statusCode();
                        if (status < 200 || status >= 300) {
                            String body = response.body() == null ? "" : response.body().replaceAll("\\s+", " ").trim();
                            if (body.length() > 120) {
                                body = body.substring(0, 120) + "...";
                            }
                            throw new IllegalStateException("获取模型列表失败 (HTTP " + status + "): " + body);
                        }
                        return parseModelIds(response.body());
                    });
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** 解析模型 id 列表：标准 data 数组与裸数组都接受，空缺 id 的条目跳过。 */
    static java.util.List<String> parseModelIds(String body) {
        java.util.List<String> modelIds = new java.util.ArrayList<>();
        if (body == null || body.isBlank()) {
            return modelIds;
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            JsonNode data = root.isArray() ? root : root.path("data");
            if (!data.isArray()) {
                return modelIds;
            }
            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            for (JsonNode model : data) {
                String id = model.path("id").asText("").trim();
                if (!id.isEmpty()) {
                    seen.add(id);
                }
            }
            modelIds.addAll(seen);
            modelIds.sort(String.CASE_INSENSITIVE_ORDER);
        } catch (Exception ignored) {
            // 非 JSON 响应按空列表处理，由调用方提示"未返回模型"。
        }
        return modelIds;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String value = baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    /**
     * A models endpoint can be healthy while the configured model is rejected by
     * chat completions. Validate it when the provider advertises a non-empty list,
     * while keeping compatibility with gateways that return an empty data array.
     */
    private static void validateAdvertisedModel(String body, String configuredModel) {
        if (body == null || body.isBlank() || configuredModel == null || configuredModel.isBlank()) {
            return;
        }
        try {
            JsonNode data = MAPPER.readTree(body).path("data");
            if (!data.isArray()) {
                return;
            }
            java.util.List<String> modelIds = new java.util.ArrayList<>();
            for (JsonNode model : data) {
                String id = model.path("id").asText("").trim();
                if (!id.isEmpty()) {
                    modelIds.add(id);
                }
            }
            if (!modelIds.isEmpty() && !modelIds.contains(configuredModel.trim())) {
                throw new IllegalStateException("连接成功，但模型 " + configuredModel.trim()
                        + " 不在接口返回的可用模型列表中: " + String.join(", ", modelIds));
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception ignored) {
            // A non-standard models response must not make a healthy gateway unusable.
        }
    }
}
