package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.SelectionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class UiaSelectionSidecarClient {
    private static final Logger log = LoggerFactory.getLogger(UiaSelectionSidecarClient.class);
    private static final int DEFAULT_TIMEOUT_SECONDS = 3;
    private static final int MAX_TEXT_LENGTH = 8_000;

    private final ObjectMapper mapper;
    private final int timeoutSeconds;
    private final Path configuredPath;

    public UiaSelectionSidecarClient() {
        this(resolveConfiguredPath(), DEFAULT_TIMEOUT_SECONDS, new ObjectMapper());
    }

    public UiaSelectionSidecarClient(Path configuredPath, int timeoutSeconds, ObjectMapper mapper) {
        this.configuredPath = configuredPath;
        this.timeoutSeconds = timeoutSeconds;
        this.mapper = mapper;
    }

    public SelectionResult getSelectedText() {
        Path executable = resolveExecutable();
        if (executable == null) {
            return SelectionResult.failure("未找到 UIA 侧车可执行文件，请先构建 native/UiaSelection 或通过 -Dslizm.trans.sidecar.path 指定路径");
        }

        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(executable.toAbsolutePath().toString());
            pb.redirectErrorStream(false);
            process = pb.start();

            Process active = process;
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> readFully(active.getInputStream()));
            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> readFully(active.getErrorStream()));

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return SelectionResult.failure("读取选区超时");
            }

            String stdout = stdoutFuture.get(1, TimeUnit.SECONDS).trim();
            String stderr = stderrFuture.get(1, TimeUnit.SECONDS).trim();
            int exit = process.exitValue();
            if (exit != 0) {
                String detail = !stderr.isBlank() ? stderr : stdout;
                return SelectionResult.failure("侧车退出码 " + exit + (detail.isBlank() ? "" : ": " + detail));
            }
            if (stdout.isBlank()) {
                return SelectionResult.failure("侧车未返回选区内容");
            }
            return parseOutput(stdout);
        } catch (TimeoutException e) {
            return SelectionResult.failure("读取侧车输出超时");
        } catch (Exception e) {
            log.warn("调用 UIA 侧车失败: {}", e.toString());
            return SelectionResult.failure("调用 UIA 侧车失败: " + e.getMessage());
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    public SelectionResult parseOutput(String output) {
        String raw = output == null ? "" : output.trim();
        if (raw.isEmpty()) {
            return SelectionResult.failure("空选区");
        }

        if (raw.startsWith("{")) {
            try {
                JsonNode root = mapper.readTree(raw);
                String status = root.path("status").asText("success");
                String text = root.path("text").asText("");
                boolean truncated = root.path("truncated").asBoolean(false);
                String error = root.path("error").asText(null);
                if (!"success".equalsIgnoreCase(status)) {
                    return SelectionResult.failure(error == null || error.isBlank() ? "侧车返回失败状态" : error);
                }
                return successFromText(text, truncated);
            } catch (Exception e) {
                log.debug("JSON 解析失败，回退纯文本: {}", e.toString());
            }
        }
        return successFromText(raw, false);
    }

    private SelectionResult successFromText(String text, boolean truncated) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            return SelectionResult.failure("未检测到选中文本");
        }
        boolean wasTruncated = truncated;
        if (value.length() > MAX_TEXT_LENGTH) {
            value = value.substring(0, MAX_TEXT_LENGTH);
            wasTruncated = true;
        }
        return SelectionResult.success(value, wasTruncated);
    }

    private Path resolveExecutable() {
        List<Path> candidates = new ArrayList<>();
        if (configuredPath != null) {
            candidates.add(configuredPath);
        }
        candidates.add(Path.of("native/UiaSelection/bin/Release/net8.0-windows/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/bin/Release/net8.0-windows/win-x64/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/publish/UiaSelection.exe"));
        String userDir = System.getProperty("user.dir");
        if (userDir != null) {
            candidates.add(Path.of(userDir, "native/UiaSelection/bin/Release/net8.0-windows/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/publish/UiaSelection.exe"));
        }

        for (Path candidate : candidates) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static Path resolveConfiguredPath() {
        String override = System.getProperty("slizm.trans.sidecar.path");
        if (override == null || override.isBlank()) {
            override = System.getenv("SLIZM_TRANS_SIDECAR");
        }
        if (override == null || override.isBlank()) {
            return null;
        }
        return Path.of(override.trim());
    }

    private static String readFully(InputStream is) {
        try {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}