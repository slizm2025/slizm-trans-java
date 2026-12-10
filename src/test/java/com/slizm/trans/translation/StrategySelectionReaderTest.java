package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.windows.SelectionStrategyMemory;
import com.slizm.trans.model.SelectionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StrategySelectionReaderTest {
    @TempDir
    Path tempDir;

    @Test
    void passesFallbackSettingThroughForUnlearnedWindowClass() {
        FakeDelegate delegate = new FakeDelegate(success("t", SelectionResult.GATE_UIA, "Win"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, new SelectionStrategyMemory(tempDir.resolve("mem.json")),
                () -> true, hwnd -> "Win");

        reader.readSelectedText(42L);

        assertEquals(new Invocation(42L, true, false), delegate.invocations.get(0));
    }

    @Test
    void passesNoFallbackWhenSettingDisabled() {
        FakeDelegate delegate = new FakeDelegate(success("t", SelectionResult.GATE_UIA, "Win"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, new SelectionStrategyMemory(tempDir.resolve("mem.json")),
                () -> false, hwnd -> "Win");

        reader.readSelectedText(42L);

        assertEquals(new Invocation(42L, false, false), delegate.invocations.get(0));
    }

    @Test
    void learnsClipboardFirstAfterThreeFallbackSuccesses() {
        SelectionStrategyMemory memory = new SelectionStrategyMemory(tempDir.resolve("mem.json"));
        // 一次读取 = 一次完整链路：UIA 门控未发现选区，侧车在同一调用里剪贴板兜底成功，
        // 因此结果 gate=clipboard 且 success（fallback 标志由读取器传给侧车）。
        FakeDelegate delegate = new FakeDelegate(hwnd -> SelectionResult.success("selected", false,
                SelectionResult.GATE_CLIPBOARD, "Target", "app.exe"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, memory, () -> true, hwnd -> "Target");

        reader.readSelectedText(1L);
        reader.readSelectedText(1L);
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Target"));
        reader.readSelectedText(1L);

        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, memory.strategyFor("Target"));

        // 晋升后下一次读取直达剪贴板：不再询问 UIA（fallback=false, clipboardOnly=true）。
        reader.readSelectedText(1L);
        assertEquals(new Invocation(1L, false, true), delegate.invocations.get(3));
    }

    @Test
    void uiaHitResetsPromotionStreak() {
        SelectionStrategyMemory memory = new SelectionStrategyMemory(tempDir.resolve("mem.json"));
        // 第 3 次读取模拟 UIA 门控命中（gate=uia 且 success）：连击被打断，不得晋升。
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        FakeDelegate delegate = new FakeDelegate(ignored -> calls.getAndIncrement() == 2
                ? SelectionResult.success("selected", false,
                        SelectionResult.GATE_UIA, "Target", "app.exe")
                : SelectionResult.success("selected", false,
                        SelectionResult.GATE_CLIPBOARD, "Target", "app.exe"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, memory, () -> true, hwnd -> "Target");

        reader.readSelectedText(1L);
        reader.readSelectedText(1L);
        reader.readSelectedText(1L);
        reader.readSelectedText(1L);
        reader.readSelectedText(1L);

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Target"));
    }

    @Test
    void disablingFallbackOverridesEvenAPersistedPromotion() {
        Path path = tempDir.resolve("mem.json");
        promote(new SelectionStrategyMemory(path), "Target");
        var enabled = new java.util.concurrent.atomic.AtomicBoolean(true);
        var delegate = new FakeDelegate(success("t", SelectionResult.GATE_UIA, "Target"));
        var reader = new StrategySelectionReader(delegate, new SelectionStrategyMemory(path), enabled::get, hwnd -> "Target");
        reader.readSelectedText(42L);
        enabled.set(false);
        reader.readSelectedText(42L);
        assertEquals(List.of(new Invocation(42L, false, true), new Invocation(42L, false, false)), delegate.invocations);
    }

    @Test
    void learnedStrategyFailureDemotesBackToDefault() {
        SelectionStrategyMemory memory = new SelectionStrategyMemory(tempDir.resolve("mem.json"));
        promote(memory, "Target");
        FakeDelegate delegate = new FakeDelegate(SelectionResult.failure(
                "剪贴板复制未返回文本（超时）", SelectionResult.GATE_CLIPBOARD, "Target", "app.exe"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, memory, () -> true, hwnd -> "Target");

        SelectionResult result = reader.readSelectedText(42L);

        assertFalse(result.isSuccess());
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Target"));
        assertEquals(new Invocation(42L, false, true), delegate.invocations.get(0));
    }

    @Test
    void appendsFallbackHintWhenDisabledAndGateMissed() {
        FakeDelegate delegate = new FakeDelegate(SelectionResult.failure(
                "未检测到选中文本（UIA 未发现选区）", SelectionResult.GATE_NONE, "Target", "app.exe"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, new SelectionStrategyMemory(tempDir.resolve("mem.json")),
                () -> false, hwnd -> "Target");

        SelectionResult result = reader.readSelectedText(42L);

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("可在设置中开启「UIA 未发现选区时剪贴板兜底」"));
    }

    @Test
    void noHintWhenFallbackEnabled() {
        FakeDelegate delegate = new FakeDelegate(SelectionResult.failure(
                "未检测到选中文本（UIA 未发现选区）", SelectionResult.GATE_NONE, "Target", "app.exe"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, new SelectionStrategyMemory(tempDir.resolve("mem.json")),
                () -> true, hwnd -> "Target");

        SelectionResult result = reader.readSelectedText(42L);

        assertFalse(result.getError().contains("可在设置中开启"));
    }

    @Test
    void noHintWhenGateMetadataMissing() {
        // 旧版侧车/纯文本协议没有 gate 元数据：失败信息保持原样。
        FakeDelegate delegate = new FakeDelegate(SelectionResult.failure("未检测到选中文本"));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, new SelectionStrategyMemory(tempDir.resolve("mem.json")),
                () -> false, hwnd -> "Target");

        SelectionResult result = reader.readSelectedText(42L);

        assertEquals("未检测到选中文本", result.getError());
    }

    @Test
    void learningSkippedWhenWindowClassMissing() {
        SelectionStrategyMemory memory = new SelectionStrategyMemory(tempDir.resolve("mem.json"));
        FakeDelegate delegate = new FakeDelegate(SelectionResult.success("t", false,
                SelectionResult.GATE_CLIPBOARD, null, null));
        StrategySelectionReader reader = new StrategySelectionReader(
                delegate, memory, () -> true, hwnd -> null);

        for (int i = 0; i < 5; i++) {
            reader.readSelectedText(1L);
        }

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("AnyClass"));
    }

    private static void promote(SelectionStrategyMemory memory, String windowClass) {
        memory.recordFallbackSuccess(windowClass);
        memory.recordFallbackSuccess(windowClass);
        memory.recordFallbackSuccess(windowClass);
    }

    private static SelectionResult success(String text, String gate, String windowClass) {
        return SelectionResult.success(text, false, gate, windowClass, "app.exe");
    }

    private record Invocation(long hwnd, boolean clipboardFallback, boolean clipboardOnly) {
    }

    /** 记录每次调用的策略参数与结果。 */
    private static final class FakeDelegate implements SelectionReader {
        private final java.util.function.LongFunction<SelectionResult> responder;
        private final List<Invocation> invocations = new ArrayList<>();

        FakeDelegate(SelectionResult fixed) {
            this(ignored -> fixed);
        }

        FakeDelegate(java.util.function.LongFunction<SelectionResult> responder) {
            this.responder = responder;
        }

        @Override
        public long captureSourceWindow() {
            return 1L;
        }

        @Override
        public SelectionResult readSelectedText() {
            return readSelectedText(captureSourceWindow());
        }

        @Override
        public SelectionResult readSelectedText(long sourceHwnd) {
            return readSelectedText(sourceHwnd, false, false);
        }

        @Override
        public SelectionResult readSelectedText(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
            invocations.add(new Invocation(sourceHwnd, clipboardFallback, clipboardOnly));
            return responder.apply(sourceHwnd);
        }
    }
}
