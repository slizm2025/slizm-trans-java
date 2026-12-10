package com.slizm.trans.infrastructure.windows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelectionStrategyMemoryTest {
    @TempDir
    Path tempDir;

    private SelectionStrategyMemory createMemory() {
        return new SelectionStrategyMemory(tempDir.resolve("selection-strategies.json"));
    }

    @Test
    void defaultsToUiaFirst() {
        SelectionStrategyMemory memory = createMemory();
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Chrome_WidgetWin_1"));
        // 窗口类缺失（解析失败/无窗口）按默认策略处理。
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor(null));
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor(" "));
    }

    @Test
    void promotesAfterThreeConsecutiveFallbackSuccesses() {
        SelectionStrategyMemory memory = createMemory();
        memory.recordFallbackSuccess("MyAppWindow");
        memory.recordFallbackSuccess("MyAppWindow");
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("MyAppWindow"));

        memory.recordFallbackSuccess("MyAppWindow");

        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, memory.strategyFor("MyAppWindow"));
    }

    @Test
    void promotionSurvivesRestart() throws Exception {
        Path storage = tempDir.resolve("selection-strategies.json");
        SelectionStrategyMemory first = new SelectionStrategyMemory(storage);
        first.recordFallbackSuccess("App");
        first.recordFallbackSuccess("App");
        first.recordFallbackSuccess("App");
        assertTrue(Files.exists(storage));

        SelectionStrategyMemory restarted = new SelectionStrategyMemory(storage);

        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, restarted.strategyFor("App"));
    }

    @Test
    void uiaHitResetsPromotionStreak() {
        SelectionStrategyMemory memory = createMemory();
        memory.recordFallbackSuccess("App");
        memory.recordFallbackSuccess("App");
        memory.recordUiaHit("App");
        memory.recordFallbackSuccess("App");
        memory.recordFallbackSuccess("App");

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("App"));
    }

    @Test
    void fallbackFailureResetsPromotionStreak() {
        SelectionStrategyMemory memory = createMemory();
        memory.recordFallbackSuccess("App");
        memory.recordFallbackSuccess("App");
        memory.recordFallbackFailure("App");
        memory.recordFallbackSuccess("App");
        memory.recordFallbackSuccess("App");

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("App"));
    }

    @Test
    void forgetRemovesLearnedStrategy() {
        SelectionStrategyMemory memory = createMemory();
        promote(memory, "App");
        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, memory.strategyFor("App"));

        assertTrue(memory.forget("App"));

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("App"));
        assertFalse(memory.forget("App"));
    }

    @Test
    void ignoresBlankWindowClass() {
        SelectionStrategyMemory memory = createMemory();
        memory.recordFallbackSuccess(null);
        memory.recordFallbackSuccess(" ");
        memory.recordUiaHit(null);
        memory.recordFallbackFailure(" ");
        assertFalse(memory.forget(null));
        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Anything"));
    }

    @Test
    void corruptStorageIsHandledAsEmpty() throws Exception {
        Path storage = tempDir.resolve("selection-strategies.json");
        Files.writeString(storage, "{not valid json");

        SelectionStrategyMemory memory = new SelectionStrategyMemory(storage);

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("App"));
        // 损坏文件按空处理后仍可正常学习并覆盖。
        promote(memory, "App");
        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, memory.strategyFor("App"));
    }

    @Test
    void capacityBoundBlocksNewPromotions() {
        SelectionStrategyMemory memory = createMemory();
        for (int i = 0; i < 64; i++) {
            promote(memory, "Class" + i);
        }
        assertEquals(SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST, memory.strategyFor("Class0"));

        // 容量已满：第 65 个窗口类连击达阈值也不晋升。
        promote(memory, "Class64");

        assertEquals(SelectionStrategyMemory.Strategy.UIA_FIRST, memory.strategyFor("Class64"));
    }

    private static void promote(SelectionStrategyMemory memory, String windowClass) {
        memory.recordFallbackSuccess(windowClass);
        memory.recordFallbackSuccess(windowClass);
        memory.recordFallbackSuccess(windowClass);
    }
}
