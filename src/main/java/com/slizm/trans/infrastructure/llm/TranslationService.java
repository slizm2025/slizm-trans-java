package com.slizm.trans.infrastructure.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.slizm.trans.model.TranslationResult;
import com.slizm.trans.model.TranslationSettings;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

public class TranslationService {
    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final TranslationSettings settings;
    private final String apiKey;

    public TranslationService(TranslationSettings settings, String apiKey) {
        this(settings, apiKey, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build(), new ObjectMapper());
    }

    public TranslationService(TranslationSettings settings, String apiKey, HttpClient httpClient, ObjectMapper mapper) {
        this.settings = settings;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.httpClient = httpClient;
        this.mapper = mapper;
    }

    public CompletableFuture<TranslationResult> translate(String text) {
        if (apiKey.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalStateException("API Key 未配置"));
        }
        if (text == null || text.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("原文为空"));
        }

        try {
            settings.validate();
            String body = buildRequestBody(text);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(settings.normalizedBaseUrl() + "/chat/completions"))
                    .timeout(Duration.ofSeconds(45))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> parseTranslationResponse(text, response));
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    public String buildRequestBody(String text) throws Exception {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", settings.getModelName());
        root.put("temperature", 0.2);

        ArrayNode messages = root.putArray("messages");
        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", buildSystemPrompt());

        ObjectNode user = messages.addObject();
        user.put("role", "user");
        user.put("content", text);
        return mapper.writeValueAsString(root);
    }

    private String buildSystemPrompt() {
        String source = settings.getSourceLanguage();
        String target = settings.getTargetLanguage();
        if ("auto".equalsIgnoreCase(source)) {
            return "You are a professional translator. Detect the source language automatically and translate the user text into "
                    + target + ". Return only the translated text without explanations.";
        }
        return "You are a professional translator. Translate the user text from "
                + source + " into " + target + ". Return only the translated text without explanations.";
    }

    private TranslationResult parseTranslationResponse(String sourceText, HttpResponse<String> response) {
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body();
        if (status < 200 || status >= 300) {
            throw new IllegalStateException("翻译 API 返回 HTTP " + status + ": " + summarizeBody(body));
        }
        try {
            JsonNode root = mapper.readTree(body);
            JsonNode content = root.path("choices").path(0).path("message").path("content");
            if (content.isMissingNode() || content.asText("").isBlank()) {
                throw new IllegalStateException("翻译 API 响应缺少译文内容");
            }
            String translated = content.asText().trim();
            if (translated.isEmpty()) {
                throw new IllegalStateException("译文为空");
            }
            String model = root.path("model").asText(settings.getModelName());
            return new TranslationResult(sourceText, translated, model);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("无法解析翻译 API 响应: " + summarizeBody(body), e);
        }
    }

    private static String summarizeBody(String body) {
        if (body == null || body.isBlank()) {
            return "(empty body)";
        }
        String compact = body.replaceAll("\\s+", " ").trim();
        return compact.length() > 180 ? compact.substring(0, 180) + "..." : compact;
    }
}