package com.slizm.trans.infrastructure.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 本地 HTTP 选词入口（借鉴 nextai-translator 的 SnipDo 插件模式）：
 * 承认 Windows 上没有统一选区 API，让成熟划词工具（SnipDo/AutoHotkey 等）
 * 负责取词，把文本 POST 进来，彻底绕开剪贴板模拟的固有缺陷。
 *
 * <p>安全边界：只绑 127.0.0.1 回环地址；请求体上限 {@value #MAX_BODY_BYTES} 字节；
 * 超过上限、非 POST、路径不对、空文本分别返回明确状态码；可选令牌头
 * {@code X-Slizm-Token} 防止本机其他程序误触发。</p>
 */
public final class SelectionHttpServer implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(SelectionHttpServer.class);
    static final int MAX_BODY_BYTES = 65_536;
    static final String TOKEN_HEADER = "X-Slizm-Token";
    static final String SELECTION_PATH = "/selection";

    private final HttpServer server;
    private final ExecutorService executor;

    private SelectionHttpServer(HttpServer server, ExecutorService executor) {
        this.server = server;
        this.executor = executor;
    }

    /**
     * 启动监听。端口被占用等启动失败直接抛出，由调用方决定降级方式
     * （应用启动路径里是记日志继续跑，不影响主功能）。
     */
    public static SelectionHttpServer start(int port,
                                            Consumer<String> textHandler,
                                            Supplier<String> tokenSupplier) throws IOException {
        Objects.requireNonNull(textHandler, "textHandler");
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "slizm-selection-http");
            thread.setDaemon(true);
            return thread;
        });
        server.createContext(SELECTION_PATH, exchange -> {
            // 每个请求独立 try/catch：单次失败只影响该请求，不拖垮监听线程。
            try {
                handle(exchange, textHandler, tokenSupplier, mapper);
            } catch (Exception e) {
                log.debug("处理外部选中文本失败: {}", e.toString());
                respond(exchange, 500, "{\"status\":\"error\"}", mapper);
            } finally {
                exchange.close();
            }
        });
        server.setExecutor(executor);
        server.start();
        return new SelectionHttpServer(server, executor);
    }

    private static void handle(HttpExchange exchange,
                               Consumer<String> textHandler,
                               Supplier<String> tokenSupplier,
                               ObjectMapper mapper) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!SELECTION_PATH.equals(path)) {
            respond(exchange, 404, "{\"status\":\"not found\"}", mapper);
            return;
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            respond(exchange, 405, "{\"status\":\"method not allowed\"}", mapper);
            return;
        }
        String expectedToken = tokenSupplier == null ? "" : tokenSupplier.get();
        if (expectedToken != null && !expectedToken.isBlank()) {
            String provided = exchange.getRequestHeaders().getFirst(TOKEN_HEADER);
            if (provided == null || !expectedToken.equals(provided)) {
                respond(exchange, 403, "{\"status\":\"forbidden\"}", mapper);
                return;
            }
        }

        byte[] body;
        try (InputStream input = exchange.getRequestBody()) {
            body = input.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (body.length > MAX_BODY_BYTES) {
            respond(exchange, 413, "{\"status\":\"payload too large\"}", mapper);
            return;
        }
        String text = new String(body, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            respond(exchange, 400, "{\"status\":\"empty text\"}", mapper);
            return;
        }

        textHandler.accept(text);
        respond(exchange, 200, "{\"status\":\"accepted\"}", mapper);
    }

    private static void respond(HttpExchange exchange, int statusCode, String json, ObjectMapper mapper)
            throws IOException {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(statusCode, payload.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(payload);
        }
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
