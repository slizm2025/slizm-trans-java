package com.slizm.trans.translation;

import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationResult;
import com.slizm.trans.model.TranslationSettings;
import com.slizm.trans.infrastructure.llm.TranslationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationFlowTest {
    private final FakeSelectionReader selectionReader = new FakeSelectionReader();
    private final FakeTranslationEngine engine = new FakeTranslationEngine();
    private final RecordingView view = new RecordingView();
    private final RecordingStatus status = new RecordingStatus();
    private final RecordingHistory history = new RecordingHistory();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final TranslationFlow flow = new TranslationFlow(
            selectionReader, engine, view, status, history, executor);

    @AfterEach
    void closeFlow() {
        flow.close();
    }

    @Test
    void selectionSourcesUseOneFlowAndPreserveCapturedWindow() {
        selectionReader.capturedWindow = 77L;
        flow.translateSelection();
        await(() -> selectionReader.completedReads.get() == 1);
        assertEquals(77L, selectionReader.lastWindow);
        // 选区读取完成不代表 translateText 已经入队：等请求真正建起来再取，否则会读到空列表。
        await(() -> engine.requests.size() == 1);
        // 完成第一个在途翻译，清空在途标记，避免「相同文本在途去重」影响后续选区。
        engine.requests.get(0).complete(result("第一次译文"));
        await(() -> view.events.contains("complete:第一次译文"));

        selectionReader.next = SelectionResult.success("第二次选中的文本", false);
        selectionReader.capturedWindow = 0L;
        flow.translateSelection();
        await(() -> selectionReader.completedReads.get() == 2);
        await(() -> engine.requests.size() == 2);
        assertNull(selectionReader.lastWindow);
    }

    @Test
    void selectionReadDoesNotPresentViewUntilSelectionIsCaptured() {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());

        // Presenting the panel here can steal focus from the source application.
        assertTrue(view.events.isEmpty());
        assertTrue(engine.requests.isEmpty());

        selectionReader.releaseRead();
        await(() -> !engine.requests.isEmpty());
        engine.requests.get(0).complete(result("你好"));

        await(() -> view.events.contains("complete:你好"));
        assertFalse(view.events.contains("preparing"));
        assertTrue(view.events.indexOf("begin:selected text") < view.events.indexOf("complete:你好"));
    }

    @Test
    void selectionFailureDoesNotPresentPreparingView() {
        selectionReader.next = SelectionResult.failure("无法读取选区");
        selectionReader.blockNextRead();

        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        assertTrue(view.events.isEmpty());
        selectionReader.releaseRead();

        await(() -> view.events.stream().anyMatch(event -> event.contains("无法读取选区")));
        assertFalse(view.events.contains("preparing"));
        assertTrue(engine.requests.isEmpty());
    }

    @Test
    void latestSelectionWaitsForActiveReadAndSupersedesIt() throws Exception {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());

        flow.translateSelection(11L);
        assertEquals(1, selectionReader.reads.get());

        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertEquals(2, selectionReader.reads.get());
        assertEquals(11L, selectionReader.lastWindow);
        assertEquals(1, engine.requests.size());
    }

    @Test
    void slowSelectionCannotReplaceNewerDirectTranslation() throws Exception {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        flow.translateText("newer text");
        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);

        assertEquals(1, engine.requests.size());
        assertFalse(engine.requests.get(0).isCancelled());
        assertFalse(view.events.contains("begin:selected text"));
    }

    @Test
    void slowSelectionFailureCannotReplaceNewerDirectTranslation() throws Exception {
        selectionReader.next = SelectionResult.failure("stale failure");
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        flow.translateText("newer text");
        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);

        assertFalse(view.events.stream().anyMatch(event -> event.contains("stale failure")));
        assertFalse(engine.requests.get(0).isCancelled());
    }

    @Test
    void slowSelectionExceptionCannotReplaceNewerDirectTranslation() throws Exception {
        selectionReader.failure = new IllegalStateException("stale exception");
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        flow.translateText("newer text");
        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertFalse(view.events.stream().anyMatch(event -> event.contains("stale exception")));
        assertFalse(engine.requests.get(0).isCancelled());
    }

    @Test
    void languageChangeInvalidatesPendingSelection() throws Exception {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        flow.setLanguages("en", "ja");
        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertTrue(engine.requests.isEmpty());
    }

    @Test
    void preparingSelectionSuppressesOldViewUpdatesAndStillJoinsSameText() throws Exception {
        flow.translateText("selected text");
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        view.events.clear();
        engine.listeners.get(0).onDelta("buffered");
        assertTrue(view.events.isEmpty());

        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertEquals(1, engine.requests.size());
        assertFalse(engine.requests.get(0).isCancelled());
        assertTrue(view.events.contains("append:buffered"));
    }

    @Test
    void latinTextToEnglishMustReachTranslationEngine() {
        flow.setLanguages("auto", "en");
        for (String text : List.of("Bonjour le monde", "Hola mundo", "Guten Tag")) {
            flow.translateText(text);
        }
        assertEquals(3, engine.requests.size());
        assertFalse(view.events.stream().anyMatch(event -> event.startsWith("show:")));
    }

    @Test
    void completionDuringPreparationIsCachedWithoutReplacingPreparingView() throws Exception {
        flow.translateText("selected text");
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        view.events.clear();
        status.events.clear();
        engine.requests.get(0).complete(result("cached output"));
        assertTrue(view.events.isEmpty());
        assertTrue(status.events.isEmpty());

        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertEquals(1, engine.requests.size());
        assertTrue(view.events.contains("show:selected text:cached output"));
    }

    @Test
    void obsoleteQueuedSelectionsAreSkipped() throws Exception {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());
        flow.translateSelection(11L);
        flow.translateSelection(12L);
        selectionReader.releaseRead();
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        assertEquals(2, selectionReader.reads.get());
        assertEquals(12L, selectionReader.lastWindow);
        assertEquals(1, engine.requests.size());
    }

    @Test
    void configureReplacesEngineLanguagesAndCacheTogether() {
        flow.configure(engine, "en", "zh-Hans", "old");
        flow.translateText("cached text");
        engine.requests.get(0).complete(result("old cached output"));
        flow.translateText("pending text");
        FakeTranslationEngine replacement = new FakeTranslationEngine();

        flow.configure(replacement, "en", "ja", "new");
        assertTrue(engine.requests.get(1).isCancelled());
        assertEquals(0, flow.cachedTranslationCount());
        flow.translateText("cached text");
        assertEquals(1, replacement.requests.size());
        replacement.requests.get(0).complete(result("new output"));
        assertEquals(List.of("en", "ja"), history.languages.get(1));
    }

    @Test
    void configureWithSameFingerprintPreservesCache() {
        flow.configure(engine, "en", "ja", "same");
        flow.translateText("cached text");
        engine.requests.get(0).complete(result("cached output"));
        FakeTranslationEngine replacement = new FakeTranslationEngine();
        flow.configure(replacement, "en", "ja", "same");
        flow.translateText("cached text");
        assertTrue(replacement.requests.isEmpty());
        assertTrue(view.events.contains("show:cached text:cached output"));
    }

    @Test
    void uncertainLanguageKeepsAutoHistoryAndModelDetection() {
        SourceCapturingEngine capturingEngine = new SourceCapturingEngine();
        TranslationFlow detectingFlow = new TranslationFlow(
                selectionReader, capturingEngine, view, status, history, executor);
        try {
            detectingFlow.setLanguages("auto", "en");
            detectingFlow.translateText("Bonjour le monde");
            assertEquals(List.of(LanguageDetector.UNKNOWN), capturingEngine.effectiveSources);
            capturingEngine.requests.get(0).complete(result("Hello world"));
            assertEquals(List.of("auto", "en"), history.languages.get(0));
        } finally {
            detectingFlow.close();
        }
    }

    @Test
    void selectionFailureDoesNotStartTranslation() {
        selectionReader.next = SelectionResult.failure("无法读取选区");

        flow.translateSelection(10L);

        await(() -> view.events.stream().anyMatch(event -> event.contains("无法读取选区")));
        assertTrue(engine.requests.isEmpty());
        assertEquals(List.of(), history.records);
    }

    @Test
    void newTranslationCancelsOldAndFiltersLateCallbacks() {
        flow.translateText("old");
        flow.translateText("new");

        assertTrue(engine.requests.get(0).isCancelled());
        engine.listeners.get(0).onDelta("old delta");
        engine.listeners.get(0).onRestart();
        engine.listeners.get(1).onDelta("new delta");
        engine.listeners.get(1).onRestart();
        engine.requests.get(0).complete(result("old result"));
        engine.requests.get(1).complete(result("new result"));

        assertFalse(view.events.contains("append:old delta"));
        assertEquals(1, view.events.stream().filter("restart"::equals).count());
        assertTrue(view.events.contains("append:new delta"));
        assertTrue(view.events.contains("complete:new result"));
        assertEquals(1, history.records.size());
        assertEquals("new result", history.records.get(0).getTranslatedText());
        assertEquals(List.of("thinking", "thinking", "result:new result"), status.events);
    }

    @Test
    void translationFailureIsShownWithoutHistory() {
        flow.translateText("text");
        engine.requests.get(0).completeExceptionally(new IllegalStateException("network down"));

        assertEquals(List.of("begin:text", "complete:翻译失败: network down"), view.events);
        assertTrue(history.records.isEmpty());
        assertEquals(List.of("thinking", "failed:network down"), status.events);
    }

    @Test
    void successDeliversEventsAndRecordsHistory() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("hello");
        engine.listeners.get(0).onDelta("你");
        engine.listeners.get(0).onRestart();
        engine.listeners.get(0).onDelta("你好");
        engine.requests.get(0).complete(result("你好"));

        assertEquals(List.of("begin:hello", "append:你", "restart", "append:你好", "complete:你好"), view.events);
        assertEquals(1, history.records.size());
        assertEquals(List.of("en", "zh-Hans"), history.languages.get(0));
        assertEquals(List.of("thinking", "result:你好"), status.events);
    }

    @Test
    void closeCancelsCurrentRequestAndRejectsNewWork() {
        flow.translateText("before close");
        CompletableFuture<TranslationResult> request = engine.requests.get(0);

        flow.close();
        flow.translateText("after close");
        flow.translateSelection(12L);

        assertTrue(request.isCancelled());
        assertEquals(1, engine.requests.size());
        assertEquals(0, selectionReader.reads.get());
    }

    @Test
    void concurrentTranslationEntrancesKeepTheLatestRequestCancellable() throws Exception {
        BlockingFirstTranslationEngine blockingEngine = new BlockingFirstTranslationEngine();
        ExecutorService flowExecutor = Executors.newSingleThreadExecutor();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        TranslationFlow concurrentFlow = new TranslationFlow(
                selectionReader, blockingEngine, view, status, history, flowExecutor);
        try {
            Future<?> first = callers.submit(() -> concurrentFlow.translateText("old"));
            assertTrue(blockingEngine.firstTranslateStarted.await(2, TimeUnit.SECONDS));

            Future<?> second = callers.submit(() -> concurrentFlow.translateText("new"));
            blockingEngine.releaseFirstTranslate.countDown();

            first.get(2, TimeUnit.SECONDS);
            second.get(2, TimeUnit.SECONDS);
            assertEquals(2, blockingEngine.requests.size());

            concurrentFlow.close();
            assertTrue(blockingEngine.requests.get(0).isCancelled());
            assertTrue(blockingEngine.requests.get(1).isCancelled());
        } finally {
            blockingEngine.releaseFirstTranslate.countDown();
            concurrentFlow.close();
            callers.shutdownNow();
        }
    }

    @Test
    void repeatedTranslationOfSameTextUsesCache() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("hello");
        engine.listeners.get(0).onDelta("你好");
        engine.requests.get(0).complete(result("你好"));
        await(() -> view.events.contains("complete:你好"));
        assertEquals(1, engine.requests.size());

        // 第二次同文本：命中缓存，不应再调用引擎。
        view.events.clear();
        status.events.clear();
        flow.translateText("hello");
        await(() -> view.events.stream().anyMatch(e -> e.startsWith("show:hello")));

        assertEquals(1, engine.requests.size(), "缓存命中不应再次调用引擎");
        assertTrue(view.events.contains("show:hello:你好"));
        assertTrue(status.events.contains("result:你好"));
    }

    @Test
    void translationWhileInFlightDoesNotStartSecondRequest() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("hello"); // 第一次，保持未完成
        assertEquals(1, engine.requests.size());

        // 在途去重：同文本仍在飞，不应再建请求，只重放面板。
        flow.translateText("hello");
        assertEquals(1, engine.requests.size(), "在途去重不应重复请求");
        assertTrue(view.events.contains("begin:hello"));

        // 旧流继续吐字，仍正确驱动视图（token 未变）。
        engine.listeners.get(0).onDelta("你好");
        engine.requests.get(0).complete(result("你好"));
        await(() -> view.events.contains("complete:你好"));
    }

    @Test
    void configFingerprintChangeInvalidatesCache() {
        flow.setLanguages("en", "zh-Hans");
        flow.setCacheFingerprint("model-a");
        flow.translateText("hello");
        engine.requests.get(0).complete(result("你好"));
        await(() -> view.events.contains("complete:你好"));
        assertEquals(1, engine.requests.size());

        // 换模型（或改提示词/输出选项/密钥）后，旧译文不再可用。
        flow.setCacheFingerprint("model-b");
        flow.translateText("hello");
        assertEquals(2, engine.requests.size(), "配置指纹变化后缓存应失效");
    }

    @Test
    void manualCacheClearRefetchesTranslation() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("hello");
        engine.requests.get(0).complete(result("你好"));
        await(() -> view.events.contains("complete:你好"));
        assertEquals(1, flow.cachedTranslationCount());

        flow.clearCache();

        assertEquals(0, flow.cachedTranslationCount());
        flow.translateText("hello");
        assertEquals(2, engine.requests.size(), "清空缓存后应重新请求");
    }

    @Test
    void structuralWhitespaceSeparatesCachedAndInFlightRequests() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("if x:\n    go()");
        engine.requests.get(0).complete(result("你好，世界"));
        await(() -> view.events.contains("complete:你好，世界"));

        view.events.clear();
        flow.translateText("if x:\r\n    go()");
        assertEquals(1, engine.requests.size());
        flow.translateText("if x: go()");
        assertEquals(2, engine.requests.size());
        flow.translateText("if x:\n go()");
        assertEquals(3, engine.requests.size());
        flow.translateText("if x:\r\n go()");
        assertEquals(3, engine.requests.size());
    }

    @Test
    void languageChangeInvalidatesCache() {
        flow.setLanguages("en", "zh-Hans");
        flow.translateText("hello");
        engine.requests.get(0).complete(result("你好"));
        await(() -> view.events.contains("complete:你好"));
        assertEquals(1, engine.requests.size());

        flow.setLanguages("en", "ja"); // 配置变更清空缓存
        flow.translateText("hello");
        assertEquals(2, engine.requests.size(), "换语言后缓存应失效并重新翻译");
    }

    @Test
    void autoDetectModeRunsDetectorAndPassesEffectiveSourceToEngine() {
        RecordingDetector detector = new RecordingDetector();
        detector.next = "ja";
        SourceCapturingEngine capturingEngine = new SourceCapturingEngine();
        TranslationFlow detectingFlow = new TranslationFlow(
                selectionReader, capturingEngine, view, status, history, executor, detector);
        try {
            detectingFlow.setLanguages("auto", "zh-Hans");
            detectingFlow.translateText("こんにちは世界");
            await(() -> !capturingEngine.requests.isEmpty());

            assertEquals(1, detector.calls.get(), "auto 模式下检测器应被调用一次");
            assertEquals("ja", capturingEngine.effectiveSources.get(0),
                    "检测出的源语言应作为 effectiveSource 传入引擎");
        } finally {
            detectingFlow.close();
        }
    }

    @Test
    void sameLanguageDoesNotSkipRequestedOutputOrCustomPrompt() {
        for (String option : List.of("phonetic", "explanation", "examples", "custom")) {
            var settings = TranslationSettings.defaults();
            settings.setShowPhonetic(option.equals("phonetic"));
            settings.setShowExplanation(option.equals("explanation"));
            settings.setShowExamples(option.equals("examples"));
            if (option.equals("custom")) {
                settings.setPromptPreset("custom");
                settings.setCustomPrompt("Give the etymology.");
            }
            var calls = new AtomicInteger();
            var service = new TranslationService(settings, "test-key") {
                @Override
                public CompletableFuture<TranslationResult> translate(String text, StreamListener listener, String source) {
                    assertEquals("ja", source);
                    calls.incrementAndGet();
                    return CompletableFuture.completedFuture(result(option));
                }
            };
            flow.configure(new TranslationServiceEngine(service), "auto", "ja", option);
            flow.translateText("こんにちは");
            assertEquals(1, calls.get(), option);
            assertTrue(view.events.contains("complete:" + option));
        }
    }

    @Test
    void autoDetectWithSourceEqualToTargetShortCircuitsWithoutRequest() {
        RecordingDetector detector = new RecordingDetector();
        detector.next = "en";
        SourceCapturingEngine capturingEngine = new SourceCapturingEngine();
        TranslationFlow detectingFlow = new TranslationFlow(
                selectionReader, capturingEngine, view, status, history, executor, detector);
        try {
            detectingFlow.setLanguages("auto", "en");
            detectingFlow.translateText("Hello world, this is a test.");
            await(() -> view.events.contains("show:Hello world, this is a test.:Hello world, this is a test."));

            assertEquals(0, capturingEngine.requests.size(), "原文即目标语言时应短路，不发起请求");
            // 短路结果不写缓存：本地检测是启发式的，误判的回显不能被缓存固化。
            // 代价只是重复一次本地检测（微秒级），行为不受影响。
            assertEquals(0, detectingFlow.cachedTranslationCount(), "短路结果不应写入缓存");

            // 再次划词同一文本：无缓存也应再次短路，依然零请求。
            view.events.clear();
            detector.next = "en";
            detectingFlow.translateText("Hello world, this is a test.");
            await(() -> view.events.contains("show:Hello world, this is a test.:Hello world, this is a test."));
            assertEquals(0, capturingEngine.requests.size(), "无缓存时重复短路仍不应发起请求");
            assertTrue(status.events.contains("result:Hello world, this is a test."));
        } finally {
            detectingFlow.close();
        }
    }

    @Test
    void japaneseTargetLeavesAmbiguousHanAndKanaToTheModel() {
        SourceCapturingEngine capturing = new SourceCapturingEngine();
        flow.configure(capturing, "auto", "ja", "test");
        flow.translateText("こんにちは");
        assertTrue(capturing.requests.isEmpty());
        flow.translateText("请立即关闭窗口。こんにちは");
        assertEquals(List.of(LanguageDetector.UNKNOWN), capturing.effectiveSources);
    }

    @Test
    void ambiguousChineseRequiresTranslationForBothScriptVariants() {
        RecordingDetector detector = new RecordingDetector();
        detector.next = "zh";
        SourceCapturingEngine capturingEngine = new SourceCapturingEngine();
        TranslationFlow detectingFlow = new TranslationFlow(
                selectionReader, capturingEngine, view, status, history, executor, detector);
        try {
            detectingFlow.setLanguages("auto", "zh-Hans");
            detectingFlow.translateText("\u8edf\u9ad4\u958b\u767c");
            assertEquals(1, capturingEngine.requests.size());
            assertFalse(view.events.stream().anyMatch(e -> e.startsWith("show:")));

            // 繁体目标不能短路：检测器无法区分简繁，简体原文仍需转换。
            view.events.clear();
            detector.next = "zh";
            detectingFlow.setLanguages("auto", "zh-Hant");
            detectingFlow.translateText("你好世界，这是一段测试文本");
            assertEquals(2, capturingEngine.requests.size());
            assertEquals("zh", capturingEngine.effectiveSources.get(0));
        } finally {
            detectingFlow.close();
        }
    }

    @Test
    void manualSourceLanguageSkipsDetector() {
        RecordingDetector detector = new RecordingDetector();
        SourceCapturingEngine capturingEngine = new SourceCapturingEngine();
        TranslationFlow detectingFlow = new TranslationFlow(
                selectionReader, capturingEngine, view, status, history, executor, detector);
        try {
            detectingFlow.setLanguages("en", "zh-Hans");
            detectingFlow.translateText("hello");
            await(() -> !capturingEngine.requests.isEmpty());

            assertEquals(0, detector.calls.get(), "手动指定源语言时不应调用检测器");
            assertNull(capturingEngine.effectiveSources.get(0),
                    "手动模式下不传 effectiveSource，由 settings 决定");
        } finally {
            detectingFlow.close();
        }
    }

    private static TranslationResult result(String text) {
        return new TranslationResult("hello", text, "test-model");
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("测试等待被中断", e);
            }
        }
        assertTrue(condition.getAsBoolean(), "等待流程事件超时");
    }

    private static final class RecordingDetector implements LanguageDetector {
        private final AtomicInteger calls = new AtomicInteger();
        private volatile String next = LanguageDetector.UNKNOWN;

        @Override
        public String detect(String text) {
            calls.incrementAndGet();
            return next;
        }
    }

    /** 记录三参 translate 的 effectiveSourceLanguage：验证检测值确实传到了引擎层。 */
    private static final class SourceCapturingEngine implements TranslationEngine {
        private final List<CompletableFuture<TranslationResult>> requests = new CopyOnWriteArrayList<>();
        private final List<String> effectiveSources = new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<TranslationResult> translate(String text, Listener listener,
                                                              String effectiveSourceLanguage) {
            effectiveSources.add(effectiveSourceLanguage);
            CompletableFuture<TranslationResult> request = new CompletableFuture<>();
            requests.add(request);
            return request;
        }

        @Override
        public CompletableFuture<TranslationResult> translate(String text, Listener listener) {
            return translate(text, listener, null);
        }
    }

    /** 换引擎必须掐断旧引擎的在途请求：迟到结果不得进视图、缓存或历史。 */
    @Test
    void setEngineCancelsInFlightRequestAndIgnoresLateResults() {
        FakeTranslationEngine first = new FakeTranslationEngine();
        TranslationFlow flow = new TranslationFlow(selectionReader, first, view, status, history, executor);
        try {
            flow.translateText("Hello world");
            await(() -> !first.requests.isEmpty());
            CompletableFuture<TranslationResult> oldTask = first.requests.get(0);

            flow.setEngine(new FakeTranslationEngine());

            assertTrue(oldTask.isCancelled(), "换引擎应取消旧引擎的在途请求");

            // 模拟旧引擎迟到：先吐增量，再完成。
            first.listeners.get(0).onDelta("stale");
            oldTask.complete(new TranslationResult("Hello world", "旧引擎译文", "old-model"));
            await(() -> oldTask.isDone());

            // 换上新引擎后一切照常工作。
            FakeTranslationEngine second = new FakeTranslationEngine();
            flow.setEngine(second);
            flow.translateText("Hello world");
            await(() -> !second.requests.isEmpty());
            second.requests.get(0).complete(new TranslationResult("Hello world", "新译文", "new-model"));
            // 成功路径走 completeStream（流式收尾），不是 show。
            await(() -> view.events.contains("complete:新译文"));

            assertFalse(view.events.contains("show:Hello world:旧引擎译文"), "被换掉的引擎不得再更新视图");
            assertFalse(view.events.contains("append:stale"), "被换掉的引擎不得再推送流式增量");
            // 历史里只应有新引擎的成功记录，旧引擎的迟到结果不得写入。
            assertEquals(1, history.records.size());
            assertEquals("新译文", history.records.get(0).getTranslatedText());
        } finally {
            flow.close();
        }
    }

    private static final class FakeSelectionReader implements SelectionReader {
        private final AtomicInteger reads = new AtomicInteger();
        private final AtomicInteger completedReads = new AtomicInteger();
        private volatile SelectionResult next = SelectionResult.success("selected text", false);
        private volatile RuntimeException failure;
        private volatile long capturedWindow;
        private volatile Long lastWindow;
        private volatile boolean block;
        private volatile CountDownLatch started = new CountDownLatch(0);
        private volatile CountDownLatch release = new CountDownLatch(0);

        @Override
        public long captureSourceWindow() {
            return capturedWindow;
        }

        @Override
        public SelectionResult readSelectedText() {
            return read(null);
        }

        @Override
        public SelectionResult readSelectedText(long sourceHwnd) {
            return read(sourceHwnd);
        }

        private SelectionResult read(Long sourceWindow) {
            reads.incrementAndGet();
            lastWindow = sourceWindow;
            try {
                if (block) {
                    started.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return SelectionResult.failure("读取被中断");
                    }
                    block = false;
                }
                if (failure != null) {
                    throw failure;
                }
                return next;
            } finally {
                completedReads.incrementAndGet();
            }
        }

        private void blockNextRead() {
            block = true;
            started = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        private boolean awaitStarted() {
            try {
                return started.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        private void releaseRead() {
            release.countDown();
        }
    }

    private static final class FakeTranslationEngine implements TranslationEngine {
        private final List<CompletableFuture<TranslationResult>> requests = new CopyOnWriteArrayList<>();
        private final List<Listener> listeners = new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<TranslationResult> translate(String text, Listener listener) {
            CompletableFuture<TranslationResult> request = new CompletableFuture<>();
            requests.add(request);
            listeners.add(listener);
            return request;
        }
    }

    private static final class BlockingFirstTranslationEngine implements TranslationEngine {
        private final List<CompletableFuture<TranslationResult>> requests = new CopyOnWriteArrayList<>();
        private final CountDownLatch firstTranslateStarted = new CountDownLatch(1);
        private final CountDownLatch releaseFirstTranslate = new CountDownLatch(1);

        @Override
        public CompletableFuture<TranslationResult> translate(String text, Listener listener) {
            if (requests.isEmpty()) {
                firstTranslateStarted.countDown();
                try {
                    releaseFirstTranslate.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("测试翻译请求被中断", e);
                }
            }
            CompletableFuture<TranslationResult> request = new CompletableFuture<>();
            requests.add(request);
            return request;
        }
    }

    private static final class RecordingView implements TranslationView {
        private final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void show(String originalText, String translatedText) {
            events.add("show:" + originalText + ":" + translatedText);
        }

        @Override
        public void beginPreparing() {
            events.add("preparing");
        }

        @Override
        public void beginStream(String originalText) {
            events.add("begin:" + originalText);
        }

        @Override
        public void appendStream(String delta) {
            events.add("append:" + delta);
        }

        @Override
        public void restartStream() {
            events.add("restart");
        }

        @Override
        public void completeStream(String fullText) {
            events.add("complete:" + fullText);
        }
    }

    private static final class RecordingStatus implements StatusReporter {
        private final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void thinking() {
            events.add("thinking");
        }

        @Override
        public void failed(String message) {
            events.add("failed:" + message);
        }

        @Override
        public void result(String translatedText) {
            events.add("result:" + translatedText);
        }
    }

    private static final class RecordingHistory implements HistoryRecorder {
        private final List<TranslationResult> records = new CopyOnWriteArrayList<>();
        private final List<List<String>> languages = new CopyOnWriteArrayList<>();

        @Override
        public void record(TranslationResult result, String sourceLanguage, String targetLanguage) {
            records.add(result);
            languages.add(List.of(sourceLanguage, targetLanguage));
        }
    }
}
