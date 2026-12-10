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

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * UIA 选区读取客户端。
 *
 * <p>性能关键路径：优先走常驻守护进程（stdin/stdout 行协议），把每次约 1.2 秒的
 * .NET 自包含进程启动成本摊销到整个应用生命周期；守护进程不可用时自动降级回
 * 传统的一次性进程模式，行为与历史版本一致。</p>
 */
public class UiaSelectionSidecarClient implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(UiaSelectionSidecarClient.class);
    private static final int DEFAULT_TIMEOUT_SECONDS = 5;
    private static final int MAX_TEXT_LENGTH = 8_000;
    /** 守护进程就绪等待：首次冷启动需解包原生库，放宽到 15 秒。 */
    private static final int DAEMON_READY_TIMEOUT_SECONDS = 15;
    /** 连续失败这么多次后，本次会话内不再尝试守护模式，全部走一次性进程。 */
    private static final int DAEMON_MAX_CONSECUTIVE_FAILURES = 3;
    private static final String DAEMON_PROPERTY = "slizm.trans.sidecar.daemon";
    /** 读到 EOF 时投递的毒丸：让挂起的 poll 立即返回失败。 */
    private static final String POISON = "";

    private final ObjectMapper mapper;
    private final int timeoutSeconds;
    private final Path configuredPath;
    private final ProcessStarter processStarter;
    private final boolean daemonEnabled;

    /** 守护进程状态由 daemonLock 保护；请求本身由单线程 selectionExecutor 串行化。 */
    private final Object daemonLock = new Object();
    private DaemonHandle daemon;
    private int daemonFailures;
    private boolean daemonDisabled;
    /** resolveExecutable 的正向缓存：找到一次后不再重复做九次文件探测。 */
    private Path cachedExecutable;

    public UiaSelectionSidecarClient() {
        this(resolveConfiguredPath(), DEFAULT_TIMEOUT_SECONDS, new ObjectMapper());
    }

    public UiaSelectionSidecarClient(Path configuredPath, int timeoutSeconds, ObjectMapper mapper) {
        this(configuredPath, timeoutSeconds, mapper, true);
    }

    UiaSelectionSidecarClient(Path configuredPath, int timeoutSeconds, ObjectMapper mapper,
                              boolean daemonEnabled) {
        this(configuredPath, timeoutSeconds, mapper, daemonEnabled,
                (executable, arguments) -> {
                    List<String> command = new ArrayList<>();
                    command.add(executable.toAbsolutePath().toString());
                    command.addAll(arguments);
                    ProcessBuilder builder = new ProcessBuilder(command);
                    // stderr 显式丢弃仅限守护进程模式：侧车偶尔向 Console.Error 写
                    // 诊断信息，而宿主从不读取这条管道——默认管道缓冲区一旦写满，
                    // 守护进程会永久阻塞在 fprintf 上，表现为"划词无响应"。
                    // one-shot 是降级诊断路径，stderr 要读出来拼进失败详情，必须保留。
                    if (arguments.size() == 1 && "--daemon".equals(arguments.get(0))) {
                        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
                    }
                    return builder.start();
                });
    }

    UiaSelectionSidecarClient(
            Path configuredPath,
            int timeoutSeconds,
            ObjectMapper mapper,
            boolean daemonEnabled,
            ProcessStarter processStarter) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("侧车超时时间必须大于 0");
        }
        this.configuredPath = configuredPath;
        this.timeoutSeconds = timeoutSeconds;
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.daemonEnabled = daemonEnabled;
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter");
    }

    /**
     * 后台预热常驻侧车：应用启动阶段调用，把进程启动（含首次解包）与 UIA COM
     * 初始化全部挪出首次划词的关键路径。任何失败都静默，划词时自动降级。
     */
    public void warmUp() {
        if (!daemonWanted()) {
            return;
        }
        Thread warmer = new Thread(() -> {
            try {
                DaemonHandle handle;
                synchronized (daemonLock) {
                    handle = ensureDaemonLocked();
                }
                if (handle != null) {
                    boolean ready = handle.awaitReady(DAEMON_READY_TIMEOUT_SECONDS);
                    log.info("UIA 侧车守护进程就绪: {}", ready);
                }
            } catch (Exception e) {
                log.debug("UIA 侧车守护进程预热失败: {}", e.toString());
            }
        }, "slizm-sidecar-warmup");
        warmer.setDaemon(true);
        warmer.start();
    }

    public long captureSourceWindow() {
        return captureSourceHwnd();
    }

    public SelectionResult getSelectedText() {
        return getSelectedText(captureSourceHwnd(), false, false);
    }

    public SelectionResult getSelectedText(long sourceHwnd) {
        return getSelectedText(sourceHwnd, false, false);
    }

    /**
     * @param clipboardFallback UIA 门控未发现选区时允许走剪贴板兜底（Ctrl+C）
     * @param clipboardOnly     跳过 UIA 枚举直达剪贴板路径（按窗口类学习到的剪贴板优先策略）
     */
    public SelectionResult getSelectedText(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
        if (Thread.currentThread().isInterrupted()) {
            return SelectionResult.failure("读取选区已取消");
        }
        SelectionResult daemonResult = tryDaemonRead(sourceHwnd, clipboardFallback, clipboardOnly);
        if (daemonResult != null) {
            return daemonResult;
        }
        return readViaOneShotProcess(sourceHwnd, clipboardFallback, clipboardOnly);
    }

    @Override
    public void close() {
        synchronized (daemonLock) {
            killDaemonLocked();
            daemonDisabled = true;
        }
    }

    // ── 守护进程模式 ────────────────────────────────────────────────

    /** 尝试用常驻进程读选区；返回 null 表示守护模式不可用，应降级到一次性进程。 */
    private SelectionResult tryDaemonRead(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
        if (!daemonWanted()) {
            return null;
        }

        DaemonHandle handle;
        synchronized (daemonLock) {
            if (daemonDisabled) {
                return null;
            }
            try {
                handle = ensureDaemonLocked();
            } catch (Exception e) {
                log.debug("启动 UIA 侧车守护进程失败: {}", e.toString());
                recordDaemonFailureLocked();
                return null;
            }
            if (handle == null) {
                return null;
            }
        }

        try {
            if (!handle.awaitReady(DAEMON_READY_TIMEOUT_SECONDS)) {
                synchronized (daemonLock) {
                    if (daemonDisabled || daemon != handle) {
                        return SelectionResult.failure("读取选区已取消");
                    }
                    recordDaemonFailureLocked();
                }
                return null;
            }
        } catch (InterruptedException e) {
            return cancelDaemonRead(handle);
        }

        synchronized (daemonLock) {
            if (daemonDisabled || daemon != handle) {
                return SelectionResult.failure("读取选区已取消");
            }
            if (handle.failed) {
                recordDaemonFailureLocked();
                return null;
            }
            try {
                handle.writeRequest(sourceHwnd, clipboardFallback, clipboardOnly);
            } catch (Exception e) {
                log.debug("向 UIA 侧车守护进程写入请求失败: {}", e.toString());
                recordDaemonFailureLocked();
                return null;
            }
        }

        String response;
        try {
            // UIA-gated reads also perform clipboard copying; all paths share the full budget.
            response = handle.responses.poll(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            return cancelDaemonRead(handle);
        }

        if (response == null || response == POISON) {
            log.debug("UIA 侧车守护进程响应超时或已退出");
            synchronized (daemonLock) {
                if (daemonDisabled || daemon != handle) {
                    return SelectionResult.failure("读取选区已取消");
                }
                recordDaemonFailureLocked();
            }
            return null;
        }

        synchronized (daemonLock) {
            daemonFailures = 0;
        }
        return parseOutput(response);
    }

    private SelectionResult cancelDaemonRead(DaemonHandle handle) {
        synchronized (daemonLock) {
            if (daemon == handle) {
                killDaemonLocked();
            }
        }
        Thread.currentThread().interrupt();
        return SelectionResult.failure("读取选区已取消");
    }

    private boolean daemonWanted() {
        if (!daemonEnabled) {
            return false;
        }
        String flag = System.getProperty(DAEMON_PROPERTY);
        return flag == null || flag.isBlank() || Boolean.parseBoolean(flag);
    }

    /** 启动（或复用）守护进程。调用方必须持有 daemonLock。返回 null 表示找不到可执行文件。 */
    private DaemonHandle ensureDaemonLocked() throws IOException {
        if (daemon != null && !daemon.failed) {
            return daemon;
        }
        killDaemonLocked();

        Path executable = resolveExecutable();
        if (executable == null) {
            // 找不到可执行文件：不视为守护模式失败，让一次性路径报告既有错误。
            return null;
        }

        Process process = processStarter.start(executable, List.of("--daemon"));
        DaemonHandle handle = new DaemonHandle(process, mapper);
        handle.start();
        daemon = handle;
        log.debug("UIA 侧车守护进程已启动");
        return handle;
    }

    private void recordDaemonFailureLocked() {
        killDaemonLocked();
        daemonFailures++;
        if (daemonFailures >= DAEMON_MAX_CONSECUTIVE_FAILURES) {
            daemonDisabled = true;
            log.warn("UIA 侧车守护进程连续失败 {} 次，本次会话内降级为一次性进程模式", daemonFailures);
        }
    }

    private void killDaemonLocked() {
        if (daemon != null) {
            daemon.kill();
            daemon = null;
        }
    }

    /** 一个存活的守护进程及其行协议读写通道。 */
    private static final class DaemonHandle {
        private final Process process;
        private final BufferedWriter writer;
        private final ObjectMapper mapper;
        private final LinkedBlockingQueue<String> responses = new LinkedBlockingQueue<>();
        /** 就绪闭锁：reader 线程收到 ready 行或读到 EOF 时打开。 */
        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile boolean failed;

        DaemonHandle(Process process, ObjectMapper mapper) {
            this.process = process;
            this.mapper = mapper;
            this.writer = new BufferedWriter(new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.UTF_8));
        }

        void start() {
            Thread reader = new Thread(this::readLoop, "slizm-sidecar-reader");
            reader.setDaemon(true);
            reader.start();
        }

        private void readLoop() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    if (isReadyLine(trimmed)) {
                        ready.countDown();
                        continue;
                    }
                    // 只入队协议行：非 JSON 行（启动噪声等）若被当作响应消费，
                    // 会被 parseOutput 当成"选中文本"返回给用户。
                    if (trimmed.startsWith("{")) {
                        responses.offer(trimmed);
                    } else {
                        log.debug("忽略侧车非协议输出: {}", trimmed);
                    }
                }
            } catch (IOException e) {
                // 进程被杀或管道断开：走 finally 的 EOF 分支。
            } finally {
                failed = true;
                ready.countDown();
                responses.offer(POISON);
            }
        }

        private boolean isReadyLine(String line) {
            // 必须解析 status 字段而非子串匹配：选中文本恰好是 "ready" 时，
            // 成功响应（{"status":"success","text":"ready",...}）也含 "ready"
            // 字样，子串匹配会把它误当就绪信号吞掉，守护进程被误杀熔断。
            try {
                JsonNode node = mapper.readTree(line);
                return node.isObject() && "ready".equals(node.path("status").asText(""));
            } catch (Exception e) {
                return false;
            }
        }

        void writeRequest(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) throws IOException {
            writer.write("{\"hwnd\":" + sourceHwnd
                    + ",\"fallback\":" + clipboardFallback
                    + ",\"clipboardOnly\":" + clipboardOnly + "}");
            writer.newLine();
            writer.flush();
        }

        boolean awaitReady(long timeoutSeconds) throws InterruptedException {
            return ready.await(timeoutSeconds, TimeUnit.SECONDS) && !failed;
        }

        void kill() {
            failed = true;
            ready.countDown();
            responses.offer(POISON);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    // ── 一次性进程模式（降级路径，行为与历史版本一致） ────────────────

    private SelectionResult readViaOneShotProcess(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
        Path executable = resolveExecutable();
        if (executable == null) {
            return SelectionResult.failure("未找到 UIA 侧车可执行文件，请先构建 native/UiaSelection 或通过 -Dslizm.trans.sidecar.path 指定路径");
        }

        List<String> arguments = new ArrayList<>();
        arguments.add("--hwnd=" + sourceHwnd);
        if (clipboardFallback) {
            arguments.add("--fallback");
        }
        if (clipboardOnly) {
            arguments.add("--clipboard-only");
        }

        Process process = null;
        InputStream stdoutStream = null;
        InputStream stderrStream = null;
        CompletableFuture<String> stdoutFuture = null;
        CompletableFuture<String> stderrFuture = null;
        try {
            process = processStarter.start(executable, arguments);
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
                String error = textOrNull(root, "error");
                String gate = textOrNull(root, "gate");
                String windowClass = textOrNull(root, "windowClass");
                String processName = textOrNull(root, "processName");
                if (!"success".equalsIgnoreCase(status)) {
                    return SelectionResult.failure(
                            error == null ? "侧车返回失败状态" : error,
                            gate, windowClass, processName);
                }
                return successFromText(text, truncated, gate, windowClass, processName);
            } catch (Exception e) {
                log.debug("侧车 JSON 解析失败: {}", e.toString());
                return SelectionResult.failure("侧车返回了无效协议");
            }
        }
        return successFromText(raw, false, null, null, null);
    }

    /**
     * JSON 字段 → 可空字符串。直接 {@code path(field).asText(null)} 不行：
     * JSON null（NullNode）会得到字面量 "null"、缺失字段（MissingNode）会得到 ""，
     * 两者都必须归一为 null，否则会污染策略学习用的窗口类键。
     */
    private static String textOrNull(JsonNode root, String field) {
        JsonNode node = root.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText();
        return value == null || value.isBlank() ? null : value;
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
            // 一次性进程（降级路径）的协议错误同样要带回元数据：
            // 策略学习的兜底提示与窗口类学习依赖 gate/windowClass。
            return SelectionResult.failure(
                    error.isBlank() ? "侧车返回失败状态" : error,
                    textOrNull(root, "gate"),
                    textOrNull(root, "windowClass"),
                    textOrNull(root, "processName"));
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

    private SelectionResult successFromText(String text, boolean truncated,
                                            String gate, String windowClass, String processName) {
        String value = text == null ? "" : text;
        if (value.isBlank()) {
            return SelectionResult.failure("未检测到选中文本", gate, windowClass, processName);
        }
        boolean wasTruncated = truncated;
        if (value.length() > MAX_TEXT_LENGTH) {
            value = value.substring(0, MAX_TEXT_LENGTH);
            wasTruncated = true;
        }
        return SelectionResult.success(value, wasTruncated, gate, windowClass, processName);
    }

    private Path resolveExecutable() {
        if (cachedExecutable != null) {
            return cachedExecutable;
        }
        List<Path> candidates = new ArrayList<>();
        if (configuredPath != null) {
            candidates.add(configuredPath);
        }
        candidates.add(Path.of("native/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/publish/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/bin/Release/net10.0-windows/win-x64/UiaSelection.exe"));
        candidates.add(Path.of("native/UiaSelection/bin/Release/net10.0-windows/UiaSelection.exe"));
        String userDir = System.getProperty("user.dir");
        if (userDir != null) {
            candidates.add(Path.of(userDir, "native/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/publish/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/bin/Release/net10.0-windows/win-x64/UiaSelection.exe"));
            candidates.add(Path.of(userDir, "native/UiaSelection/bin/Release/net10.0-windows/UiaSelection.exe"));
        }
        addApplicationDirectoryCandidate(candidates);

        for (Path candidate : candidates) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                Path resolved = candidate.toAbsolutePath().normalize();
                cachedExecutable = resolved;
                return resolved;
            }
        }
        // 未找到时不缓存：侧车可能在运行期间被构建出来，下次调用重新探测。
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
