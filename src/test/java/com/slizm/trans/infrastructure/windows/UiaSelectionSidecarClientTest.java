package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.SelectionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
                (ignored, arguments) -> new StubProcess(output, "", 1));

        SelectionResult result = sidecarClient.getSelectedText();

        assertFalse(result.isSuccess());
        assertEquals("DllNotFoundException: PresentationNative_cor3.dll", result.getError());
    }

    @Test
    void passesSourceWindowHandleArgument(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        AtomicReference<List<String>> capturedArguments = new AtomicReference<>();
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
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
    void preservesStderrForNonProtocolFailure(@TempDir Path tempDir) throws Exception {
        Path sidecar = Files.createFile(tempDir.resolve("UiaSelection.exe"));
        UiaSelectionSidecarClient sidecarClient = new UiaSelectionSidecarClient(
                sidecar,
                1,
                new ObjectMapper(),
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