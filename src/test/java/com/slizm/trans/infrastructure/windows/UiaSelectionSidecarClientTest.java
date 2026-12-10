package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.SelectionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiaSelectionSidecarClientTest {
    private final UiaSelectionSidecarClient client =
            new UiaSelectionSidecarClient(Path.of("missing-sidecar"), 1, new ObjectMapper());

    @Test
    void parsesJsonSuccess() {
        SelectionResult result = client.parseOutput("""
                {"status":"success","text":"selected text","truncated":false}
                """);
        assertTrue(result.isSuccess());
        assertEquals("selected text", result.getText());
        assertFalse(result.isTruncated());
    }

    @Test
    void parsesSelectionMetadata() {
        SelectionResult result = client.parseOutput("""
                {"status":"success","text":"text","truncated":false,"error":null,
                 "gate":"uia","windowClass":"Chrome_WidgetWin_1","processName":"chrome.exe"}
                """);
        assertTrue(result.isSuccess());
        assertEquals(SelectionResult.GATE_UIA, result.getGate());
        assertEquals("Chrome_WidgetWin_1", result.getWindowClass());
        assertEquals("chrome.exe", result.getProcessName());
    }

    @Test
    void parsesErrorWithMetadata() {
        SelectionResult result = client.parseOutput("""
                {"status":"error","text":"","truncated":false,
                 "error":"未检测到选中文本（UIA 未发现选区）","gate":"none",
                 "windowClass":"Notepad","processName":"notepad.exe"}
                """);
        assertFalse(result.isSuccess());
        assertEquals(SelectionResult.GATE_NONE, result.getGate());
        assertEquals("Notepad", result.getWindowClass());
        assertEquals("notepad.exe", result.getProcessName());
    }

    @Test
    void normalisesMissingAndNullMetadataToNull() {
        // JSON null（NullNode）与缺失字段都必须归一为 null，
        // 否则会把字面量 "null"/"" 混进策略学习用的窗口类键里。
        SelectionResult result = client.parseOutput("""
                {"status":"success","text":"text","truncated":false,"error":null,
                 "gate":null}
                """);
        assertTrue(result.isSuccess());
        assertEquals(null, result.getGate());
        assertEquals(null, result.getWindowClass());
        assertEquals(null, result.getProcessName());
    }

    @Test
    void parsesJsonError() {
        SelectionResult result = client.parseOutput("""
                {"status":"error","text":"","truncated":false,"error":"no selection"}
                """);
        assertFalse(result.isSuccess());
        assertEquals("no selection", result.getError());
    }

    @Test
    void fallsBackToPlainText() {
        SelectionResult result = client.parseOutput("plain selected text");
        assertTrue(result.isSuccess());
        assertEquals("plain selected text", result.getText());
    }

    @Test
    void acceptsUtf8BomBeforeJson() {
        SelectionResult result = client.parseOutput("\uFEFF{\"status\":\"success\",\"text\":\"selected\"}");
        assertTrue(result.isSuccess());
        assertEquals("selected", result.getText());
    }

    @Test
    void rejectsMalformedJsonLookingLikeProtocol() {
        SelectionResult result = client.parseOutput("{not-json");
        assertFalse(result.isSuccess());
        assertEquals("侧车返回了无效协议", result.getError());
    }

    @Test
    void acceptsUtf8BomBeforeProtocolError(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        String output = "\uFEFF{\"status\":\"error\",\"text\":\"\",\"truncated\":false,\"error\":\"native loader failed\"}";
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess(output, "", 1));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertEquals("native loader failed", result.getError());
    }

    @Test
    void parsesProtocolErrorBeforeNonZeroExitFallback(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        String output = """
                {"status":"error","text":"","truncated":false,"error":"DllNotFoundException: PresentationNative_cor3.dll"}
                """;
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess(output, "", 1));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertEquals("DllNotFoundException: PresentationNative_cor3.dll", result.getError());
    }

    @Test
    void parsesProtocolErrorWithMetadata(@TempDir Path tempDir) throws Exception {
        // 一次性进程（降级路径）的非零退出 + 协议错误：元数据必须带回，
        // 否则兜底提示与按窗口类的学习在降级模式下失效。
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        String output = """
                {"status":"error","text":"","truncated":false,
                 "error":"未检测到选中文本（UIA 未发现选区）","gate":"none",
                 "windowClass":"Notepad","processName":"notepad.exe"}
                """;
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess(output, "", 2));

        SelectionResult result = sidecarClient.getSelectedText(7L, false, false);

        assertFalse(result.isSuccess());
        assertEquals("未检测到选中文本（UIA 未发现选区）", result.getError());
        assertEquals(SelectionResult.GATE_NONE, result.getGate());
        assertEquals("Notepad", result.getWindowClass());
        assertEquals("notepad.exe", result.getProcessName());
    }

    @Test
    void passesSourceWindowHandleArgument(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<List<String>> capturedArguments = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> {
                    capturedArguments.set(arguments);
                    return new StubProcess("{\"status\":\"success\",\"text\":\"selected\"}", "", 0);
                });

        SelectionResult result = sidecarClient.getSelectedText();

        assertTrue(result.isSuccess());
        assertEquals(1, capturedArguments.get().size());
        assertTrue(capturedArguments.get().get(0).matches("--hwnd=\\d+"));
    }

    @Test
    void passesFallbackFlagsToOneShot(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<List<String>> capturedArguments = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> {
                    capturedArguments.set(arguments);
                    return new StubProcess("{\"status\":\"success\",\"text\":\"selected\"}", "", 0);
                });

        assertTrue(sidecarClient.getSelectedText(42L, true, true).isSuccess());

        List<String> arguments = capturedArguments.get();
        assertEquals(List.of("--hwnd=42", "--fallback", "--clipboard-only"), arguments);
    }

    @Test
    void omitsFallbackFlagsByDefault(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<List<String>> capturedArguments = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> {
                    capturedArguments.set(arguments);
                    return new StubProcess("{\"status\":\"success\",\"text\":\"selected\"}", "", 0);
                });

        sidecarClient.getSelectedText(42L);

        assertEquals(List.of("--hwnd=42"), capturedArguments.get());
    }

    @Test
    void preservesStderrForNonProtocolFailure(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess("", "native loader failed", 1));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertEquals("侧车退出码 1: native loader failed", result.getError());
    }

    @Test
    void recognisesAccessViolationExitCode(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        // -1073741819 == 0xC0000005: the sidecar crashed in TextPatternRange.GetText and produced no
        // protocol output at all. The raw exit code must not leak to the user verbatim.
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess("", "", -1073741819));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("意外崩溃"));
        assertTrue(result.getError().contains("-1073741819"));
    }

    @Test
    void recognisesStackOverflowExitCode(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess("", "", -1073741571));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("栈溢出"));
        assertTrue(result.getError().contains("-1073741571"));
    }

    @Test
    void reportsOrdinaryNegativeExitCodeAsCrash(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> new StubProcess("", "fatal-syscall", -42));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("意外崩溃"));
        assertTrue(result.getError().contains("-42"));
    }

    @Test
    void reportsAndCleansUpTimedOutSidecar(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<StubProcess> processReference = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
                false,
                (ignored, arguments) -> {
                    StubProcess process = StubProcess.hanging();
                    processReference.set(process);
                    return process;
                });

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("读取选区超时"));
        assertTrue(processReference.get().destroyed);
    }

    @Test
    void daemonServesMultipleRequestsWithoutRespawn(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        List<List<String>> invocations = new CopyOnWriteArrayList<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                5,
                new ObjectMapper(),
                true,
                (ignored, arguments) -> {
                    invocations.add(arguments);
                    return new DaemonStubProcess();
                });

        SelectionResult first = sidecarClient.getSelectedText(42L);
        SelectionResult second = sidecarClient.getSelectedText(7L);

        assertTrue(first.isSuccess());
        assertEquals("daemon-42", first.getText());
        assertTrue(second.isSuccess());
        assertEquals("daemon-7", second.getText());
        // 常驻模式只启动一次进程，两个请求复用同一实例。
        assertEquals(1, invocations.size());
        assertEquals(List.of("--daemon"), invocations.get(0));
        sidecarClient.close();
    }

    @Test
    void daemonRequestCarriesStrategyFlagsAndParsesMetadata(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<DaemonStubProcess> daemonReference = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                5,
                new ObjectMapper(),
                true,
                (ignored, arguments) -> {
                    DaemonStubProcess daemon = new DaemonStubProcess();
                    daemonReference.set(daemon);
                    return daemon;
                });

        SelectionResult result = sidecarClient.getSelectedText(42L, true, false);

        assertTrue(result.isSuccess());
        assertEquals("daemon-42", result.getText());
        assertEquals(SelectionResult.GATE_UIA, result.getGate());
        assertEquals("StubWindow", result.getWindowClass());
        assertEquals("stub.exe", result.getProcessName());
        String requestLine = daemonReference.get().receivedRequests.get(0);
        assertTrue(requestLine.contains("\"hwnd\":42"), requestLine);
        assertTrue(requestLine.contains("\"fallback\":true"), requestLine);
        assertTrue(requestLine.contains("\"clipboardOnly\":false"), requestLine);
        sidecarClient.close();
    }

    @Test
    void daemonEofFallsBackToOneShot(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        String readyOnly = "{\"status\":\"ready\",\"text\":\"\",\"truncated\":false,\"error\":null}";
        List<List<String>> invocations = new CopyOnWriteArrayList<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                5,
                new ObjectMapper(),
                true,
                (ignored, arguments) -> {
                    invocations.add(arguments);
                    return arguments.contains("--daemon")
                            ? new StubProcess(readyOnly, "", 0)
                            : new StubProcess("{\"status\":\"success\",\"text\":\"one-shot text\"}", "", 0);
                });

        SelectionResult result = sidecarClient.getSelectedText(42L);

        assertTrue(result.isSuccess());
        assertEquals("one-shot text", result.getText());
        assertEquals(2, invocations.size());
        assertEquals(List.of("--daemon"), invocations.get(0));
        assertTrue(invocations.get(1).get(0).matches("--hwnd=42"));
        sidecarClient.close();
    }

    @Test
    void coldStartupWaitsForReadyWithoutSpendingReadBudget(@TempDir Path tempDir) throws Exception {
        Path executable = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        CountDownLatch readyGate = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        DaemonStubProcess daemon = new DaemonStubProcess(readyGate, 0);
        List<List<String>> starts = new CopyOnWriteArrayList<>();
        try (var client = new UiaSelectionSidecarClient(executable, 1, new ObjectMapper(), true,
                (path, arguments) -> {
                    starts.add(arguments);
                    started.countDown();
                    return arguments.contains("--daemon") ? daemon : new StubProcess("fallback", "", 0);
                })) {
            CompletableFuture<SelectionResult> result = CompletableFuture.supplyAsync(() -> client.getSelectedText(42L));
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
                Thread.sleep(1200);
                assertFalse(result.isDone(), "Startup must not use the one-second read budget");
                assertEquals(0, daemon.requestSource.available(), "No request before ready");
            } finally {
                readyGate.countDown();
            }
            assertEquals("daemon-42", result.get(3, TimeUnit.SECONDS).getText());
            assertEquals(1, starts.size());
        }
    }

    @Test
    void ordinaryUiaReadUsesFullClipboardBudget(@TempDir Path tempDir) throws Exception {
        Path executable = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        DaemonStubProcess daemon = new DaemonStubProcess(new CountDownLatch(0), 2300);
        List<List<String>> starts = new CopyOnWriteArrayList<>();
        try (var client = new UiaSelectionSidecarClient(executable, 5, new ObjectMapper(), true,
                (path, arguments) -> {
                    starts.add(arguments);
                    return arguments.contains("--daemon") ? daemon : new StubProcess("fallback", "", 0);
                })) {
            assertEquals("daemon-42", client.getSelectedText(42L).getText());
            assertEquals(1, starts.size());
        }
    }

    @Test
    void interruptedReadyWaitDoesNotStartOneShot(@TempDir Path tempDir) throws Exception {
        assertInterruptedReadDoesNotFallback(tempDir, true);
    }

    @Test
    void interruptedResponseWaitDoesNotStartOneShot(@TempDir Path tempDir) throws Exception {
        assertInterruptedReadDoesNotFallback(tempDir, false);
    }

    private void assertInterruptedReadDoesNotFallback(Path tempDir, boolean beforeReady) throws Exception {
        Path executable = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        CountDownLatch started = new CountDownLatch(1);
        DaemonStubProcess daemon = new DaemonStubProcess(new CountDownLatch(beforeReady ? 1 : 0), 10000);
        List<List<String>> starts = new CopyOnWriteArrayList<>();
        try (var client = new UiaSelectionSidecarClient(executable, 5, new ObjectMapper(), true,
                (path, arguments) -> {
                    starts.add(arguments);
                    started.countDown();
                    return arguments.contains("--daemon") ? daemon : new StubProcess("fallback", "", 0);
                })) {
            AtomicReference<SelectionResult> result = new AtomicReference<>();
            AtomicReference<Boolean> interrupted = new AtomicReference<>(false);
            Thread reader = new Thread(() -> {
                result.set(client.getSelectedText(42L));
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            reader.start();
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
                if (!beforeReady) {
                    assertTrue(daemon.requestReceived.await(2, TimeUnit.SECONDS));
                }
                reader.interrupt();
                reader.join(2000);
                assertFalse(reader.isAlive());
                assertFalse(result.get().isSuccess());
                assertTrue(interrupted.get());
                assertEquals(1, starts.size());
                assertTrue(daemon.destroyed);
            } finally {
                reader.interrupt();
                reader.join(2000);
            }
        }
    }

    /** 用管道模拟真实的守护进程：读一行请求、回一行响应，先发 ready 行。 */
    private static final class DaemonStubProcess extends Process {
        private final PipedOutputStream requestSink = new PipedOutputStream();
        private final PipedInputStream requestSource;
        private final PipedOutputStream responseSink = new PipedOutputStream();
        private final PipedInputStream responseStream;
        private final Thread worker;
        private final CountDownLatch readyGate;
        private final CountDownLatch requestReceived = new CountDownLatch(1);
        private final long responseDelayMillis;
        private final CopyOnWriteArrayList<String> receivedRequests = new CopyOnWriteArrayList<>();
        private volatile boolean destroyed;

        DaemonStubProcess() throws IOException {
            this(new CountDownLatch(0), 0);
        }

        DaemonStubProcess(CountDownLatch readyGate, long responseDelayMillis) throws IOException {
            this.readyGate = readyGate;
            this.responseDelayMillis = responseDelayMillis;
            this.requestSource = new PipedInputStream(requestSink);
            this.responseStream = new PipedInputStream(responseSink);
            this.worker = new Thread(this::serve, "daemon-stub-worker");
            worker.setDaemon(true);
            worker.start();
        }

        private void serve() {
            try {
                readyGate.await();
                writeLine("{\"status\":\"ready\",\"text\":\"\",\"truncated\":false,\"error\":null}");
                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(requestSource, java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        receivedRequests.add(line);
                        requestReceived.countDown();
                        Thread.sleep(responseDelayMillis);
                        long hwnd = parseHwnd(line);
                        writeLine("{\"status\":\"success\",\"text\":\"daemon-" + hwnd
                                + "\",\"truncated\":false,\"error\":null,"
                                + "\"gate\":\"uia\",\"windowClass\":\"StubWindow\",\"processName\":\"stub.exe\"}");
                    }
                }
            } catch (IOException | InterruptedException ignored) {
                // 管道关闭即进程退出。
            }
        }

        private void writeLine(String line) throws IOException {
            responseSink.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            responseSink.write('\n');
            responseSink.flush();
        }

        private static long parseHwnd(String line) {
            java.util.regex.Matcher matcher =
                    java.util.regex.Pattern.compile("\"hwnd\"\\s*:\\s*(\\d+)").matcher(line);
            return matcher.find() ? Long.parseLong(matcher.group(1)) : 0L;
        }

        @Override
        public OutputStream getOutputStream() {
            return requestSink;
        }

        @Override
        public InputStream getInputStream() {
            return responseStream;
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            destroyForcibly();
        }

        @Override
        public Process destroyForcibly() {
            destroyed = true;
            worker.interrupt();
            try {
                requestSink.close();
            } catch (IOException ignored) {
                // 已关闭。
            }
            try {
                responseSink.close();
            } catch (IOException ignored) {
                // 已关闭。
            }
            return this;
        }

        @Override
        public boolean isAlive() {
            return !destroyed;
        }
    }

    private static final class StubProcess extends Process {
        private final InputStream stdout;
        private final InputStream stderr;
        private final int exitCode;
        private final boolean hanging;
        private volatile boolean destroyed;

        private StubProcess(String stdout, String stderr, int exitCode) {
            this(stdout, stderr, exitCode, false);
        }

        private StubProcess(String stdout, String stderr, int exitCode, boolean hanging) {
            this.stdout = new ByteArrayInputStream(stdout.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            this.stderr = new ByteArrayInputStream(stderr.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            this.exitCode = exitCode;
            this.hanging = hanging;
        }

        private static StubProcess hanging() {
            return new StubProcess("", "", 0, true);
        }

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return stdout;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() {
            return exitCode;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            return !hanging;
        }

        @Override
        public int exitValue() {
            if (hanging && !destroyed) {
                throw new IllegalThreadStateException("process still running");
            }
            return exitCode;
        }

        @Override
        public void destroy() {
            destroyed = true;
        }

        @Override
        public Process destroyForcibly() {
            destroyed = true;
            return this;
        }

        @Override
        public boolean isAlive() {
            return hanging && !destroyed;
        }
    }
}
