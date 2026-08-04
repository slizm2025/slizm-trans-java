package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.model.SelectionResult;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class UiaSelectionSidecarClient {
    private static final Logger log = LoggerFactory.getLogger(UiaSelectionSidecarClient.class);
    private static final int DEFAULT_TIMEOUT_SECONDS = 5;
    private static final int MAX_TEXT_LENGTH = 8_000;

    private final ObjectMapper mapper;
    private final int timeoutSeconds;
    private final Path configuredPath;
    private final ProcessStarter processStarter;

    public UiaSelectionSidecarClient() {
        this(resolveConfiguredPath(), DEFAULT_TIMEOUT_SECONDS, new ObjectMapper());
    }

    public UiaSelectionSidecarClient(Path configuredPath, int timeoutSeconds, ObjectMapper mapper) {
        this(configuredPath, timeoutSeconds, mapper,
                (executable, arguments) -> {
                    List<String> command = new ArrayList<>();
                    command.add(executable.toAbsolutePath().toString());
                    command.addAll(arguments);
                    return new ProcessBuilder(command).start();
                });
    }

    UiaSelectionSidecarClient(
            Path configuredPath,
            int timeoutSeconds,
            ObjectMapper mapper,
            ProcessStarter processStarter) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("侧车超时时间必须大于 0");
        }
        this.configuredPath = configuredPath;
        this.timeoutSeconds = timeoutSeconds;
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter");
    }

    public long captureSourceWindow() {
        return captureSourceHwnd();
    }

    public SelectionResult getSelectedText() {
        return getSelectedText(captureSourceHwnd());
    }

    public SelectionResult getSelectedText(long sourceHwnd) {
        Path executable = resolveExecutable();
        if (executable == null) {
            return SelectionResult.failure("未找到 UIA 侧车可执行文件，请先构建 native/UiaSelection 或通过 -Dslizm.trans.sidecar.path 指定路径");
        }

        Process process = null;
        InputStream stdoutStream = null;
        InputStream stderrStream = null;
        CompletableFuture<String> stdoutFuture = null;
        CompletableFuture<String> stderrFuture = null;
        try {
            process = processStarter.start(executable, List.of("--hwnd=" + sourceHwnd));
            stdoutStream = process.getInputStream();
            stderrStream = process.getErrorStream();

            InputStream activeStdout = stdoutStream;
            InputStream activeStderr = stderrStream;
            stdoutFuture = CompletableFuture.supplyAsync(() -> readFully(activeStdout));
            stderrFuture = CompletableFuture.supplyAsync(() -> readFully(activeStderr));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                return SelectionResult.failure("读取选区超时（UIA/剪贴板回退未在 " + timeoutSeconds + " 秒内完成）");
            }

            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new TimeoutException("读取侧车输出超时");
            }
            String stdout = stdoutFuture.get(remainingNanos, TimeUnit.NANOSECONDS).trim();
            remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new TimeoutException("读取侧车错误输出超时");
            }
            String stderr = stderrFuture.get(remainingNanos, TimeUnit.NANOSECONDS).trim();
            int exit = process.exitValue();
            if (exit != 0) {
                SelectionResult protocolError = parseProtocolError(stdout);
                if (protocolError != null) {
                    return protocolError;
                }

                String crashMessage = describeCrashExitCode(exit, stderr, stdout);
                if (crashMessage != null) {
                    return SelectionResult.failure(crashMessage);
                }

                String detail = !stderr.isBlank() ? stderr : stdout;
                return SelectionResult.failure("侧车退出码 " + exit + (detail.isBlank() ? "" : ": " + truncate(detail)));
            }
            if (stdout.isBlank()) {
                return SelectionResult.failure("侧车未返回选区内容");
            }
            return parseOutput(stdout);
        } catch (TimeoutException e) {
            return SelectionResult.failure("读取选区超时（侧车输出未在 " + timeoutSeconds + " 秒内完成）");
        } catch (Exception e) {
            log.warn("调用 UIA 侧车失败: {}", e.toString());
            return SelectionResult.failure("调用 UIA 侧车失败: " + e.getMessage());
        } finally {
            if (stdoutFuture != null) {
                stdoutFuture.cancel(true);
            }
            if (stderrFuture != null) {
                stderrFuture.cancel(true);
            }
            closeQuietly(stdoutStream);
            closeQuietly(stderrStream);
            if (process != null) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
                try {
                    process.waitFor(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public SelectionResult parseOutput(String output) {
        String raw = normalizeProtocolText(output);
        if (raw.isEmpty()) {
            return SelectionResult.failure("空选区");
        }

        if (raw.startsWith("{")) {
            try {
                JsonNode root = mapper.readTree(raw);
                if (!root.isObject() || !root.has("status")) {
                    return SelectionResult.failure("侧车返回了无效协议");
                }
                String status = root.path("status").asText("");
                String text = root.path("text").asText("");
                boolean truncated = root.path("truncated").asBoolean(false);
                String error = root.path("error").asText(null);
                if (!"success".equalsIgnoreCase(status)) {
                    return SelectionResult.failure(error == null || error.isBlank() ? "侧车返回失败状态" : error);
                }
                return successFromText(text, truncated);
            } catch (Exception e) {
                log.debug("侧车 JSON 解析失败: {}", e.toString());
                return SelectionResult.failure("侧车返回了无效协议");
            }
        }
        return successFromText(raw, false);
    }

    private static String normalizeProtocolText(String output) {
        if (output == null) {
            return "";
        }
        return output.replaceFirst("^\\uFEFF", "").trim();
    }

    private SelectionResult parseProtocolError(String output) {
        String raw = normalizeProtocolText(output);
        if (!raw.startsWith("{")) {
            return null;
        }


        try {
            JsonNode root = mapper.readTree(raw);
            if (!root.isObject()) {
                return null;
            }
            String status = root.path("status").asText("");
            if (!"error".equalsIgnoreCase(status)) {
                return null;
            }
            String error = root.path("error").asText("");
            return SelectionResult.failure(error.isBlank() ? "侧车返回失败状态" : error);
        } catch (Exception e) {
            log.debug("侧车错误 JSON 解析失败: {}", e.toString());
            return null;
        }
    }

    // Recognises well-known Windows fatal exit codes that .NET cannot survive (the sidecar crashes
    // before it can emit a JSON error). Translates these into a plain message instead of leaking the
    // raw signed exit code (e.g. -1073741819) to the user. Returns null when the code is ordinary.
    private static String describeCrashExitCode(int exit, String stderr, String stdout) {
        // 0xC0000005 unsigned == -1073741819 signed; AccessViolation from native UIA providers.
        if (exit == -1073741819) {
            return "UIA 侧车意外崩溃（退出码 -1073741819 / 0xC0000005）。请重试或确认目标应用支持 Ctrl+C 复制";
        }
        // 0xC00000FD == -1073741571; stack overflow in the provider.
        if (exit == -1073741571) {
            return "UIA 侧车崩溃（栈溢出，退出码 " + exit + "）。请重试";
        }
        // 其他负退出码多为 NT 状态码，倾向视为崩溃。
        if (exit < 0) {
            String detail = !stderr.isBlank() ? stderr : (!stdout.isBlank() ? stdout : "");
            return "UIA 侧车意外崩溃（退出码 " + exit + "）"
                    + (detail.isBlank() ? "" : ": " + truncate(detail));
        }
        return null;
    }

    // Keeps detail lines short enough for the translucent result panel and avoids dumping very long
    // stack traces into the user-facing message.
    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        final int limit = 300;
        return value.length() <= limit ? value : value.substring(0, limit) + "…";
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
        candidates.add(Path.of("native/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/publish/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/bin/Release/net8.0-windows/win-x64/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/bin/Release/net8.0-windows/UiaSelection.exe"));
        String userDir = System.getProperty("user.dir");
        if (userDir != null) {
            candidates.add(Path.of(userDir, "native/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/publish/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/bin/Release/net8.0-windows/win-x64/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/bin/Release/net8.0-windows/UiaSelection.exe"));
        }
        addApplicationDirectoryCandidate(candidates);

        for (Path candidate : candidates) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private void addApplicationDirectoryCandidate(List<Path> candidates) {
        try {
            Path location = Path.of(UiaSelectionSidecarClient.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            Path applicationDirectory = Files.isDirectory(location) ? location : location.getParent();
            if (applicationDirectory != null) {
                candidates.add(applicationDirectory.resolve("native/UiaSelection.exe"));
            }
        } catch (Exception e) {
            log.debug("无法解析应用目录以定位 UIA 侧车: {}", e.toString());
        }
    }

    private static long captureSourceHwnd() {
        if (!SecretStores.isWindows()) {
            return 0L;
        }

        try {
            WinDef.HWND hwnd = User32.INSTANCE.GetForegroundWindow();
            Pointer pointer = hwnd == null ? null : hwnd.getPointer();
            return pointer == null ? 0L : Pointer.nativeValue(pointer);
        } catch (Exception e) {
            log.debug("无法捕获源窗口句柄: {}", e.toString());
            return 0L;
        }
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

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException e) {
            log.debug("关闭侧车输出流失败: {}", e.toString());
        }
    }

    @FunctionalInterface
    interface ProcessStarter {
        Process start(Path executable, List<String> arguments) throws IOException;
    }
}
