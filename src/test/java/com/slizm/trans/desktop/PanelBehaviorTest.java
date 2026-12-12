package com.slizm.trans.desktop;

import com.slizm.trans.model.LanguageOption;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 面板 JavaFX 生命周期测试：验证显示状态由用户操作控制，而不是由计时器控制。
 * 无显示环境时跳过，因为 JavaFX Stage 无法在 headless 模式下可靠验证。
 */
class PanelBehaviorTest {

    private static final long TIMEOUT_SECONDS = 10;

    @BeforeAll
    static void ensureJavaFxStarted() throws Exception {
        try {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(started::countDown);
            Assumptions.assumeTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "JavaFX 启动超时");
        } catch (IllegalStateException alreadyRunning) {
            // toolkit 已由其它测试启动，直接复用
        } catch (Throwable headless) {
            Assumptions.assumeTrue(false, "JavaFX 环境不可用: " + headless);
        }
        Platform.setImplicitExit(false);
    }

    @BeforeEach
    void disableDesktopObserverForDeterministicJavaFxAssertions() throws Exception {
        runOnFx(() -> Panel.setDesktopClickObservationEnabled(false));
    }

    @AfterEach
    void closePanel() throws Exception {
        runOnFx(Panel::dispose);
        await(() -> !isPanelShowing(), "面板关闭超时");
        runOnFx(() -> {
            Panel.setLanguageBridge(null);
            Panel.setDesktopClickObservationEnabled(true);
        });
    }

    @Test
    void prepareBuildsStageWithoutShowingIt() throws Exception {
        runOnFx(Panel::prepare);

        await(() -> panelStage() != null, "预建未创建面板舞台");
        assertFalse(panelStage().isShowing(), "预建阶段不得弹出可见窗口");
    }

    @Test
    void preparedStageIsReusedOnFirstShow() throws Exception {
        runOnFx(Panel::prepare);
        await(() -> panelStage() != null, "预建未创建面板舞台");
        Stage prepared = panelStage();

        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        assertTrue(prepared == panelStage(), "首次弹出应复用预建的舞台，而不是重建场景图");
    }

    /**
     * 上游给出完整译文后，打字机必须立刻把剩余内容冲出来：
     * 用户看到的是"卡在半句"还是"整段落地"，差别就在这一拍。
     */
    @Test
    void completeStreamRendersFullTextWithin120Milliseconds() throws Exception {
        String full = "这是一段用于验证收尾速度的译文，长度足以让打字机产生明显积压。";

        runOnFx(() -> Panel.beginStream("原文"));
        await(PanelBehaviorTest::isPanelShowing, "流式面板显示超时");
        runOnFx(() -> Panel.appendStream(full.substring(0, 8)));
        runOnFx(() -> Panel.completeStream(full));

        long deadline = System.nanoTime() + 120_000_000L;
        while (System.nanoTime() < deadline && !full.equals(translatedText())) {
            Thread.sleep(4);
        }
        assertEquals(full, translatedText(), "完成后应在 120 ms 内呈现完整译文");
        await(() -> !isStreaming(), "流式播放收尾超时");
    }

    @Test
    void lateFailureCannotReopenDismissedStream() throws Exception {
        var view = new com.slizm.trans.translation.PanelTranslationView();
        view.beginStream("原文", 42L);
        runOnFx(() -> ((Button) scene().lookup(".close-button")).fire());
        assertFalse(isPanelShowing());
        view.completeStream("翻译失败: network down", 42L);
        runOnFx(() -> assertFalse(isPanelShowing()));
    }

    @Test
    void newerFxRequestIsNotOverwrittenByQueuedBackgroundResult() throws Exception {
        var view = new com.slizm.trans.translation.PanelTranslationView();
        runOnFx(() -> {
            java.util.concurrent.CompletableFuture.runAsync(() -> view.show("old", "old result")).join();
            view.show("new", "new result");
        });
        assertEquals("new result", translatedText());
    }

    @Test
    void completionDoesNotDependOnAnotherAnimationTick() throws Exception {
        runOnFx(() -> {
            Panel.beginStream("source");
            readField("typewriter", javafx.animation.Timeline.class).stop();
            Panel.appendStream("partial");
            Panel.completeStream("final text");
            assertEquals("final text", readField("translatedLabel", Label.class).getText());
            assertFalse(isStreaming());
        });
    }

    @Test
    void cachedResultIsMeasuredAtLayoutAndNotAtDispatch() throws Exception {
        var recorder = com.slizm.trans.translation.LatencyRecorder.get();
        recorder.reset();
        runOnFx(() -> {
            long superseded = recorder.start();
            Panel.show("one", "obsolete", superseded);
            Panel.show("two", "displayed", recorder.start());
            assertEquals(0, recorder.sampleCount());
        });
        await(() -> recorder.sampleCount() == 1, "未记录最终可见的缓存结果");
        String summary = recorder.summary();
        assertTrue(summary.contains("热键→首包 P50 n/a"), summary);
        assertFalse(summary.contains("热键→面板 P50 n/a"), summary);
        assertFalse(summary.contains("热键→首字上屏 P50 n/a"), summary);
    }

    @Test
    void finishedStreamPreservesReadingPositionOrFollowsBottom() throws Exception {
        String page = "text line\n".repeat(120);
        for (double pos : new double[]{0.30, 1.0}) {
            runOnFx(() -> {
                Panel.beginStream("source");
                Panel.appendStream(page);
                try {
                    var tick = Panel.class.getDeclaredMethod("typewriterTick");
                    tick.setAccessible(true);
                    tick.invoke(null);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                var scroll = readField("translatedScroll", javafx.scene.control.ScrollPane.class);
                scroll.layout();
                scroll.setVvalue(pos);
                double before = scroll.getContent().getLayoutBounds().getHeight() - scroll.getViewportBounds().getHeight();
                assertTrue(before > 0);
                Panel.completeStream(page + page);
                scroll.layout();
                double after = scroll.getContent().getLayoutBounds().getHeight() - scroll.getViewportBounds().getHeight();
                assertTrue(after > before);
                if (pos < 1) {
                    assertEquals(pos * before, scroll.getVvalue() * after, 3.0);
                } else {
                    assertEquals(1, scroll.getVvalue(), 0.001);
                }
            });
        }
    }

    @Test
    void smallStreamingBatchesNeverReadPastPendingCharacters() throws Exception {
        for (int length : new int[]{1, 2, 4, 5}) {
            String text = "abcde".substring(0, length);
            runOnFx(() -> {
                Panel.beginStream("source");
                readField("typewriter", javafx.animation.Timeline.class).stop();
                Panel.appendStream(text);
                try {
                    var tick = Panel.class.getDeclaredMethod("typewriterTick");
                    tick.setAccessible(true);
                    // Also exercise a 1/2-character remainder after the first three characters.
                    tick.invoke(null);
                    tick.invoke(null);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError("Playback failed for length " + length, e);
                }
                assertEquals(text, readField("streamShown", StringBuilder.class).toString());
                assertEquals(0, readField("streamPending", StringBuilder.class).length());
            });
        }
    }

    @Test
    void completedTranslationRemainsVisiblePastFormerMinimumTimeout() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        // 旧逻辑对最短译文使用 6 秒自动隐藏；超过该窗口后仍应保持显示。
        Thread.sleep(6500);
        assertTrue(isPanelShowing(), "完成译文不应因时间到期自动隐藏");
    }

    @Test
    void completedStreamingTranslationRemainsVisible() throws Exception {
        runOnFx(() -> Panel.beginStream("原文"));
        await(PanelBehaviorTest::isPanelShowing, "流式面板显示超时");
        runOnFx(() -> Panel.appendStream("流式译文"));
        runOnFx(() -> Panel.completeStream("流式译文"));
        await(() -> !isStreaming(), "流式播放完成超时");

        assertTrue(isPanelShowing(), "流式翻译完成后面板应保持显示");
        Thread.sleep(1000);
        assertTrue(isPanelShowing(), "流式翻译完成后不应自动隐藏");
    }

    @Test
    void closeButtonDismissesPanel() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            Button closeButton = (Button) scene().lookup(".close-button");
            closeButton.fire();
        });
        await(() -> !isPanelShowing(), "关闭按钮未关闭面板");
    }

    @Test
    void escapeDismissesPanel() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> scene().getRoot().fireEvent(new KeyEvent(
                KeyEvent.KEY_PRESSED,
                "", "", KeyCode.ESCAPE,
                false, false, false, false)));
        await(() -> !isPanelShowing(), "Esc 未关闭面板");
    }

    @Test
    void clickInsidePanelDoesNotDismissIt() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            Node card = scene().lookup(".panel-card");
            card.fireEvent(mousePressed(10));
        });
        assertTrue(isPanelShowing(), "点击面板内部不应关闭面板");
    }

    @Test
    void firstOutsideClickAfterShortcutActivationDismissesPanel() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            Stage stage = panelStage();
            Panel.simulateDesktopPrimaryClick(stage.getX() - 20, stage.getY() - 20);
        });
        await(() -> !isPanelShowing(), "快捷键唤起后的第一次外部点击未关闭面板");
    }

    @Test
    void clickOutsideCardDismissesPanel() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            Node wrapper = scene().getRoot();
            wrapper.fireEvent(mousePressed(1));
        });
        await(() -> !isPanelShowing(), "点击面板外部未关闭面板");
    }

    @Test
    void interactiveControlsRemainAvailableWithoutDismissingPanel() throws Exception {
        runOnFx(() -> Panel.show("原文", "译文"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            Node copyButton = scene().lookup(".copy-button");
            Node sourceCombo = scene().lookup(".lang-combo");
            Node scrollPane = scene().lookup(".panel-scroll");
            assertNotNull(copyButton, "复制按钮未创建");
            assertNotNull(sourceCombo, "语言选择器未创建");
            assertNotNull(scrollPane, "滚动区域未创建");
            copyButton.fireEvent(mousePressed(10));
            sourceCombo.fireEvent(mousePressed(10));
            scrollPane.fireEvent(mousePressed(10));
        });
        assertTrue(isPanelShowing(), "面板内部交互不应触发关闭");
    }

    @Test
    void swappingLanguagesRetranslatesCurrentOriginalText() throws Exception {
        AtomicReference<LanguageChange> change = installLanguageBridge("en", "zh-Hans");
        runOnFx(() -> Panel.show("hello", "你好"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> ((Button) scene().lookup(".swap-button")).fire());

        assertEquals(new LanguageChange("zh-Hans", "en", "hello"), change.get());
    }

    @Test
    void pickingTargetLanguageRetranslatesCurrentOriginalText() throws Exception {
        AtomicReference<LanguageChange> change = installLanguageBridge("en", "zh-Hans");
        runOnFx(() -> Panel.show("hello", "你好"));
        await(PanelBehaviorTest::isPanelShowing, "面板显示超时");

        runOnFx(() -> {
            @SuppressWarnings("unchecked")
            ComboBox<LanguageOption> target = (ComboBox<LanguageOption>) scene()
                    .lookup("#target-language-combo");
            target.getSelectionModel().select(
                    target.getItems().stream()
                            .filter(option -> "ja".equals(option.code()))
                            .findFirst()
                            .orElseThrow());
        });

        assertEquals(new LanguageChange("en", "ja", "hello"), change.get());
    }

    private static AtomicReference<LanguageChange> installLanguageBridge(String source, String target)
            throws Exception {
        AtomicReference<LanguageChange> change = new AtomicReference<>();
        runOnFx(() -> Panel.setLanguageBridge(new Panel.LanguageBridge() {
            @Override
            public String sourceLanguage() {
                return source;
            }

            @Override
            public String targetLanguage() {
                return target;
            }

            @Override
            public String promptPresetId() {
                return "general";
            }

            @Override
            public void languagesChanged(String newSource, String newTarget, String retranslateText) {
                change.set(new LanguageChange(newSource, newTarget, retranslateText));
            }
        }));
        return change;
    }

    private record LanguageChange(String source, String target, String retranslateText) {
    }

    private static MouseEvent mousePressed(double coordinate) {
        return new MouseEvent(
                MouseEvent.MOUSE_PRESSED,
                coordinate, coordinate, coordinate, coordinate,
                MouseButton.PRIMARY, 1,
                false, false, false, false, false,
                true, false, false, false, false,
                null);
    }

    private static Scene scene() {
        return panelStage().getScene();
    }

    private static boolean isPanelShowing() {
        return readField("panelStage", Stage.class) != null
                && readField("panelStage", Stage.class).isShowing();
    }

    private static boolean isStreaming() {
        return readField("streaming", Boolean.class);
    }

    private static Stage panelStage() {
        return readField("panelStage", Stage.class);
    }

    /** 在 FX 线程上读当前显示的译文文本（含流式播放已放出的部分）。 */
    private static String translatedText() throws Exception {
        AtomicReference<String> text = new AtomicReference<>();
        runOnFx(() -> text.set(readField("translatedLabel", Label.class).getText()));
        return text.get() == null ? "" : text.get();
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(String name, Class<T> type) {
        try {
            Field field = Panel.class.getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("读取 Panel 状态失败: " + name, e);
        }
    }

    private static void runOnFx(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "JavaFX 操作超时");
        if (failure.get() != null) {
            throw new AssertionError("JavaFX 操作失败", failure.get());
        }
    }

    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertTrue(condition.getAsBoolean(), message);
    }
}
