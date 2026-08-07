package com.slizm.trans.translation;

import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UncheckedIOException;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class TranslationFlow implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TranslationFlow.class);

    private final SelectionReader selectionReader;
    private final TranslationView view;
    private final StatusReporter statusReporter;
    private final HistoryRecorder historyRecorder;
    private final ExecutorService selectionExecutor;
    private final Object requestLock = new Object();
    private final AtomicBoolean selectionInFlight = new AtomicBoolean(false);
    private final AtomicInteger requestCounter = new AtomicInteger();

    private volatile TranslationEngine engine;
    private volatile CompletableFuture<?> currentTask;
    private volatile String sourceLanguage = "";
    private volatile String targetLanguage = "";
    private volatile boolean closed;

    public TranslationFlow(SelectionReader selectionReader,
                           TranslationEngine engine,
                           TranslationView view,
                           StatusReporter statusReporter,
                           HistoryRecorder historyRecorder,
                           ExecutorService selectionExecutor) {
        this.selectionReader = Objects.requireNonNull(selectionReader, "selectionReader");
        this.engine = engine;
        this.view = Objects.requireNonNull(view, "view");
        this.statusReporter = Objects.requireNonNull(statusReporter, "statusReporter");
        this.historyRecorder = Objects.requireNonNull(historyRecorder, "historyRecorder");
        this.selectionExecutor = Objects.requireNonNull(selectionExecutor, "selectionExecutor");
    }

    public void setEngine(TranslationEngine engine) {
        if (!closed) {
            this.engine = engine;
        }
    }

    public void setLanguages(String sourceLanguage, String targetLanguage) {
        this.sourceLanguage = sourceLanguage == null ? "" : sourceLanguage;
        this.targetLanguage = targetLanguage == null ? "" : targetLanguage;
    }

    public long captureSourceWindow() {
        return closed ? 0L : selectionReader.captureSourceWindow();
    }

    public void translateSelection() {
        submitSelectionRead(captureSourceWindow());
    }

    public void translateSelection(long sourceHwnd) {
        submitSelectionRead(sourceHwnd);
    }

    public void translateText(String text) {
        if (text == null || text.isBlank()) {
            return;
        }

        synchronized (requestLock) {
            if (closed) {
                return;
            }

            int token = requestCounter.incrementAndGet();
            cancelCurrentRequestLocked();
            view.beginStream(text);
            statusReporter.thinking();

            TranslationEngine active = engine;
            if (active == null) {
                showOnCurrentRequest(token, () -> view.show(text, "翻译服务未初始化"));
                statusReporter.failed("翻译服务未初始化");
                return;
            }

            TranslationEngine.Listener listener = new TranslationEngine.Listener() {
                @Override
                public void onDelta(String delta) {
                    if (isCurrent(token)) {
                        view.appendStream(delta);
                    }
                }

                @Override
                public void onRestart() {
                    if (isCurrent(token)) {
                        view.restartStream();
                    }
                }
            };

            try {
                CompletableFuture<TranslationResult> task = active.translate(text, listener);
                currentTask = task;
                if (task == null) {
                    completeRequest(token, text, null, null);
                } else {
                    task.whenComplete((result, error) -> completeRequest(token, text, result, error));
                }
            } catch (Exception e) {
                completeRequest(token, text, null, e);
            }
        }
    }

    public void showMessage(String originalText, String message) {
        if (!closed) {
            view.show(originalText, message);
        }
    }

    @Override
    public void close() {
        synchronized (requestLock) {
            if (closed) {
                return;
            }
            closed = true;
            requestCounter.incrementAndGet();
            cancelCurrentRequestLocked();
            currentTask = null;
        }
        selectionExecutor.shutdownNow();
    }

    private void submitSelectionRead(long sourceHwnd) {
        if (closed || !selectionInFlight.compareAndSet(false, true)) {
            return;
        }

        try {
            selectionExecutor.execute(() -> {
                try {
                    SelectionResult selection = sourceHwnd == 0L
                            ? selectionReader.readSelectedText()
                            : selectionReader.readSelectedText(sourceHwnd);
                    if (closed) {
                        return;
                    }
                    if (selection == null || !selection.isSuccess() || !selection.hasText()) {
                        String message = selection == null || selection.getError() == null
                                ? "未检测到选中文本"
                                : selection.getError();
                        showMessage("", message);
                        return;
                    }
                    String text = selection.getText();
                    if (selection.isTruncated()) {
                        log.info("选区文本已截断，长度={}", text.length());
                    }
                    translateText(text);
                } catch (Exception e) {
                    if (!closed) {
                        log.warn("读取选区失败: {}", e.toString());
                        showMessage("", "读取选区失败: " + e.getMessage());
                    }
                } finally {
                    selectionInFlight.set(false);
                }
            });
        } catch (RuntimeException e) {
            selectionInFlight.set(false);
            if (!closed) {
                log.warn("提交选区读取任务失败: {}", e.toString());
                showMessage("", "读取选区失败: " + e.getMessage());
            }
        }
    }

    private void completeRequest(int token, String originalText, TranslationResult result, Throwable error) {
        if (!isCurrent(token)) {
            return;
        }
        try {
            if (error != null) {
                Throwable cause = unwrap(error);
                if (cause instanceof CancellationException) {
                    log.debug("翻译请求已取消");
                    return;
                }
                log.warn("翻译失败: {}", cause.toString());
                String message = userFacingMessage(cause);
                view.show(originalText, "翻译失败: " + message);
                statusReporter.failed(message);
                return;
            }
            if (result == null) {
                String message = "翻译未返回结果";
                view.show(originalText, message);
                statusReporter.failed(message);
                return;
            }
            historyRecorder.record(result, sourceLanguage, targetLanguage);
            view.completeStream(result.getTranslatedText());
            statusReporter.result(result.getTranslatedText());
        } finally {
            clearCurrentTask(token);
        }
    }

    private void cancelCurrentRequestLocked() {
        CompletableFuture<?> task = currentTask;
        if (task != null) {
            task.cancel(true);
        }
    }

    private void clearCurrentTask(int token) {
        synchronized (requestLock) {
            if (requestCounter.get() == token) {
                currentTask = null;
            }
        }
    }

    private boolean isCurrent(int token) {
        return !closed && requestCounter.get() == token;
    }

    private void showOnCurrentRequest(int token, Runnable action) {
        if (isCurrent(token)) {
            action.run();
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException
                || current instanceof ExecutionException
                || current instanceof UncheckedIOException)
                && current.getCause() != null
                && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private static String userFacingMessage(Throwable error) {
        Throwable current = unwrap(error);
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : message;
    }
}
