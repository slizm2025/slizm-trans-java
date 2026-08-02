package com.slizm.trans.infrastructure.pet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 向桌宠上报翻译状态。桌宠未安装或未运行时全部静默跳过，
 * 所有网络调用异步且吞掉异常，绝不影响翻译主链路。
 */
public final class PetStatusClient {

    private static final Logger log = LoggerFactory.getLogger(PetStatusClient.class);
    private static final String SOURCE = "translator";
    private static final long ENDPOINT_CACHE_MS = 5_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(600))
            .build();

    private static volatile Endpoint cachedEndpoint;
    private static volatile long cachedAt;
    private static volatile boolean warned;

    private PetStatusClient() {
    }

    /** 翻译开始：桌宠进入思考状态。 */
    public static void thinking() {
        send("busy", "翻译中", null, 120_000);
    }

    /** 翻译完成：桌宠头顶气泡显示译文。 */
    public static void result(String translatedText) {
        send("success", "翻译完成", translatedText, 6_000);
    }

    /** 翻译失败：气泡显示错误信息。 */
    public static void failed(String message) {
        send("error", "翻译失败", message, 6_000);
    }

    /** 回到空闲（例如请求被取消且无后续请求）。 */
    public static void idle() {
        send("idle", null, null, 0);
    }

    private static void send(String state, String label, String bubble, long ttlMillis) {
        try {
            Endpoint endpoint = resolveEndpoint();
            if (endpoint == null) {
                return;      // 桌宠未运行，静默跳过
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("source", SOURCE);
            payload.put("state", state);
            if (label != null) {
                payload.put("label", label);
            }
            if (bubble != null && !bubble.isBlank()) {
                payload.put("bubble", bubble);
                payload.put("bubbleTitle", label);
            }
            if (ttlMillis > 0) {
                payload.put("ttl", ttlMillis);
            }

            byte[] body = MAPPER.writeValueAsBytes(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.url))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("X-Pet-Token", endpoint.token)
                    .timeout(Duration.ofSeconds(2))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HTTP.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .exceptionally(error -> {
                        // 桌宠可能刚退出，端点文件已失效：清缓存后静默重试发现
                        cachedEndpoint = null;
                        log.debug("桌宠上报失败: {}", error.toString());
                        return null;
                    });
        } catch (Exception e) {
            log.debug("桌宠上报异常: {}", e.toString());
        }
    }

    private static Endpoint resolveEndpoint() {
        long now = System.currentTimeMillis();
        Endpoint cached = cachedEndpoint;
        if (cached != null && now - cachedAt < ENDPOINT_CACHE_MS) {
            return cached;
        }

        Path file = endpointFile();
        if (file == null || !Files.isReadable(file)) {
            cachedEndpoint = null;
            cachedAt = now;
            if (!warned) {
                warned = true;
                log.debug("未发现桌宠端点文件，跳过状态上报: {}", file);
            }
            return null;
        }

        try {
            JsonNode node = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String url = node.path("url").asText(null);
            String token = node.path("token").asText(null);
            if (url == null || token == null) {
                return null;
            }
            Endpoint endpoint = new Endpoint(url, token);
            cachedEndpoint = endpoint;
            cachedAt = now;
            warned = false;
            return endpoint;
        } catch (Exception e) {
            log.debug("读取桌宠端点失败: {}", e.toString());
            cachedEndpoint = null;
            cachedAt = now;
            return null;
        }
    }

    /** 桌宠 Electron 应用的 userData 目录：%APPDATA%\desk-pet\pet-endpoint.json */
    private static Path endpointFile() {
        String override = System.getProperty("pet.endpoint");
        if (override != null && !override.isBlank()) {
            return Paths.get(override);
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            return Paths.get(appData, "desk-pet", "pet-endpoint.json");
        }
        String home = System.getProperty("user.home");
        if (home != null) {
            return Paths.get(home, ".config", "desk-pet", "pet-endpoint.json");
        }
        return null;
    }

    private record Endpoint(String url, String token) {
    }
}
