package com.slizm.trans.translation;

import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationResult;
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

        selectionReader.capturedWindow = 0L;
        flow.translateSelection();
        await(() -> selectionReader.completedReads.get() == 2);
        assertNull(selectionReader.lastWindow);
        assertEquals(2, engine.requests.size());
    }

    @Test
    void selectionReadIsSingleFlight() {
        selectionReader.blockNextRead();
        flow.translateSelection(10L);
        assertTrue(selectionReader.awaitStarted());

        flow.translateSelection(11L);
        assertEquals(1, selectionReader.reads.get());

        selectionReader.releaseRead();
        await(() -> engine.requests.size() == 1);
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

        await(() -> view.events.stream().anyMatch(event -> event.contains("翻译失败: network down")));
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

    private static final class FakeSelectionReader implements SelectionReader {
        private final AtomicInteger reads = new AtomicInteger();
        private final AtomicInteger completedReads = new AtomicInteger();
        private volatile SelectionResult next = SelectionResult.success("selected text", false);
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
