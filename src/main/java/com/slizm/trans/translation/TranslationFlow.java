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
import java.util.concurrent.atomic.AtomicInteger;

public final class TranslationFlow implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TranslationFlow.class);

    private final SelectionReader selectionReader;
    private final TranslationView view;
    private final StatusReporter statusReporter;
    private final HistoryRecorder historyRecorder;
    private final ExecutorService selectionExecutor;
    private final LanguageDetector languageDetector;
    private final Object requestLock = new Object();
    private final AtomicInteger requestCounter = new AtomicInteger();
    // Input order is independent of the HTTP request token so duplicate selections can join a stream.
    private long operationCounter;
    private boolean preparingSelection;
    /** 响应延迟埋点：热键→面板可见→首字→完成，三段计时。 */
    private final LatencyRecorder latency = LatencyRecorder.get();

    /**
     * 译文缓存（LRU）。命中即回放，避免对同源文本重复调用 LLM。
     * 键 = 配置指纹 + 归一化原文，配置变更时整体失效。
     */
    private final TranslationCache cache = new TranslationCache();
    /** 当前在途请求已流式吐出的内容，用于同文本去重命中时无缝重放。 */
    private final StringBuilder currentStreamed = new StringBuilder();
    /** 当前在途请求的原文；与未完成的 currentTask 配合做在途去重。 */
    private volatile String inFlightText = "";
    private long inFlightSession;
    /** 由上层下发的配置指纹（端点/模型/预设/提示词/输出选项/密钥摘要），不含语言。 */
    private volatile String configFingerprint = "";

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
        this(selectionReader, engine, view, statusReporter, historyRecorder, selectionExecutor,
                new LocalCharacterClassLanguageDetector());
    }

    /**
     * 注入自定义语言检测器（测试用）。生产路径用默认的本地字符类检测器。
     */
    TranslationFlow(SelectionReader selectionReader,
                    TranslationEngine engine,
                    TranslationView view,
                    StatusReporter statusReporter,
                    HistoryRecorder historyRecorder,
                    ExecutorService selectionExecutor,
                    LanguageDetector languageDetector) {
        this.selectionReader = Objects.requireNonNull(selectionReader, "selectionReader");
        this.engine = engine;
        this.view = Objects.requireNonNull(view, "view");
        this.statusReporter = Objects.requireNonNull(statusReporter, "statusReporter");
        this.historyRecorder = Objects.requireNonNull(historyRecorder, "historyRecorder");
        this.selectionExecutor = Objects.requireNonNull(selectionExecutor, "selectionExecutor");
        this.languageDetector = Objects.requireNonNull(languageDetector, "languageDetector");
    }

    public void setEngine(TranslationEngine engine) {
        synchronized (requestLock) {
            if (!closed) {
                invalidateOperationLocked();
                this.engine = engine;
                cache.clear();
            }
        }
    }

    public void configure(TranslationEngine engine, String sourceLanguage,
                          String targetLanguage, String fingerprint) {
        synchronized (requestLock) {
            if (closed) {
                return;
            }
            invalidateOperationLocked();
            this.engine = engine;
            this.sourceLanguage = sourceLanguage == null ? "" : sourceLanguage;
            this.targetLanguage = targetLanguage == null ? "" : targetLanguage;
            configFingerprint = fingerprint == null ? "" : fingerprint;
            updateCacheFingerprintLocked();
        }
    }

    public void setLanguages(String sourceLanguage, String targetLanguage) {
        synchronized (requestLock) {
            if (closed) {
                return;
            }
            // volatile 写也在锁内：避免并发 translateText 读到「新语言+旧指纹」的混合状态。
            this.sourceLanguage = sourceLanguage == null ? "" : sourceLanguage;
            this.targetLanguage = targetLanguage == null ? "" : targetLanguage;
            // 与 setEngine 同一契约：语言变化后在途的旧结果不得落缓存与视图。
            invalidateOperationLocked();
            updateCacheFingerprintLocked();
        }
    }

    /**
     * 下发配置指纹：端点、模型、预设、自定义提示词、输出选项、API Key 摘要等
     * 由 {@code AppModel} 拼好后传进来，任意一项变化即让缓存整体失效。
     */
    public void setCacheFingerprint(String fingerprint) {
        String value = fingerprint == null ? "" : fingerprint;
        synchronized (requestLock) {
            if (closed) {
                return;
            }
            // 与 setEngine 同一契约：指纹变化后在途的旧结果不得落缓存与视图。
            invalidateOperationLocked();
            configFingerprint = value;
            updateCacheFingerprintLocked();
        }
    }

    /** 手动清空译文缓存（托盘入口）。清掉只是让下一次翻译重新走网络，不影响正确性。 */
    public void clearCache() {
        synchronized (requestLock) {
            cache.clear();
        }
    }

    /** 缓存中的译文条数，供诊断与测试使用。 */
    public int cachedTranslationCount() {
        synchronized (requestLock) {
            return cache.size();
        }
    }

    private void updateCacheFingerprintLocked() {
        cache.setFingerprint(configFingerprint + '|' + sourceLanguage + '|' + targetLanguage);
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

    /** 直接翻译一段文本（未经选区读取）：独立开一次埋点会话。 */
    public void translateText(String text) {
        translateText(text, latency.start(), null);
    }

    private void translateText(String text, long session, Long selectionOperation) {
        if (text == null || text.isBlank()) {
            latency.abandon(session);
            return;
        }

        // statusReporter 可能同步读端点文件（PetStatusClient），不能持锁调用——
        // 引擎回调线程（onDelta/completeRequest）都要争 requestLock，锁内文件 IO
        // 会直接拖慢流式增量的投递。锁内只决定终态，状态上报延迟到锁外执行。
        Runnable deferredStatus = null;
        submit:
        synchronized (requestLock) {
            if (closed || (selectionOperation != null && selectionOperation != operationCounter)) {
                latency.abandon(session);
                return;
            }
            if (selectionOperation == null) {
                operationCounter++;
            }
            preparingSelection = false;

            // 在途去重：同一段文本正在翻译中（未完成的 currentTask），第二次划词不再重发请求，
            // 也不打断现有流——面板可能刚被重开（Esc 后再按），把已吐出的内容无缝重放即可。
            // 必须在递增 token 之前判断，否则会破坏在途流对旧 token 的视图更新。
            if (TranslationCache.normalize(text).equals(TranslationCache.normalize(inFlightText))
                    && currentTask != null && !currentTask.isDone()) {
                view.beginStream(text, inFlightSession);
                if (currentStreamed.length() > 0) {
                    view.appendStream(currentStreamed.toString());
                }
                // 复用在途会话的计时：这次划词没有产生新的网络请求，只是重放。
                latency.abandon(session);
                return;
            }

            // 缓存命中：同配置下同一段文本刚译过，直接回放，省去一次网络往返与模型推理。
            TranslationResult cached = cache.get(text);
            if (cached != null) {
                int token = requestCounter.incrementAndGet();
                cancelCurrentRequestLocked();
                currentTask = null;
                inFlightText = "";
                view.showResult(text, cached.getTranslatedText(), session);
                deferredStatus = () -> statusReporter.result(cached.getTranslatedText());
                break submit;
            }

            // 独立语言检测：仅当用户选「自动检测」时触发。
            // 检测为具体语言且 = 目标语言、且原文不含混排时短路（省整轮网络请求）。
            // 检测值作为 effective source language 传入引擎，替代 settings 里的 "auto"，
            // 提示词从"让模型猜"变为"Translate from X"，更精确。
            String effectiveSource = null;
            if (isAutoDetect(sourceLanguage)) {
                effectiveSource = languageDetector.detect(text);
                // 汉字和假名共存时，不能排除夹杂中文，也不能提示模型按日译日处理。
                if ("ja".equalsIgnoreCase(effectiveSource) && "ja".equalsIgnoreCase(targetLanguage)
                        && text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
                    effectiveSource = LanguageDetector.UNKNOWN;
                }
                if (engine != null && engine.allowsSameLanguageEcho()
                        && !LanguageDetector.UNKNOWN.equals(effectiveSource)
                        && sameLanguageForShortCircuit(effectiveSource, targetLanguage)
                        && !isMixedScript(text, effectiveSource)) {
                    int token = requestCounter.incrementAndGet();
                    cancelCurrentRequestLocked();
                    inFlightText = "";
                    String original = text;
                    view.showResult(text, original, session);
                    deferredStatus = () -> statusReporter.result(original);
                    // modelName 用 "local" 标记短路结果：没有模型参与，历史里可辨识。
                    // 注意不写入缓存：本地检测是启发式的（如纯汉字日文会被判成 zh），
                    // 一旦误判，错误回显会被缓存固化到配置指纹变化为止；
                    // 不缓存只损失一次本地检测（微秒级），代价可忽略。
                    break submit;
                }
            }

            int token = requestCounter.incrementAndGet();
            cancelCurrentRequestLocked();
            inFlightSession = session;
            view.beginStream(text, session);
            deferredStatus = statusReporter::thinking;
            currentStreamed.setLength(0);
            inFlightText = text;

            TranslationEngine active = engine;
            if (active == null) {
                finishFailedStream(token, session, "翻译服务未初始化");
                deferredStatus = () -> statusReporter.failed("翻译服务未初始化");
                break submit;
            }

            TranslationEngine.Listener listener = new TranslationEngine.Listener() {
                @Override
                public void onDelta(String delta) {
                    // currentStreamed 由引擎回调线程写入、由触发翻译的线程在
                    // requestLock 下读取（在途去重重放、新请求重置），必须共锁，
                    // 否则 StringBuilder 并发读写是真实的数据竞争。
                    // 校验 token 与 view 推送必须在同一锁段内：若 view 调用在锁外，
                    // 新请求 beginStream 重置面板后，旧 delta 的投递仍会落进新流。
                    synchronized (requestLock) {
                        if (!isCurrent(token)) {
                            return;
                        }
                        // 只在第一个增量打点：这一段衡量的是"面板出现后等多久看到第一个字"。
                        if (currentStreamed.length() == 0) {
                            latency.firstDelta(session);
                        }
                        currentStreamed.append(delta);
                        if (!preparingSelection) {
                            view.appendStream(delta);
                        }
                    }
                }

                @Override
                public void onRestart() {
                    synchronized (requestLock) {
                        if (!isCurrent(token)) {
                            return;
                        }
                        currentStreamed.setLength(0);
                        if (!preparingSelection) {
                            view.restartStream();
                        }
                    }
                }
            };

            // 语言快照：历史记录应反映本次请求实际使用的语言，
            // 而不是完成时刻的 volatile 值（期间用户可能已切换语言）。
            String historySource = isAutoDetect(sourceLanguage)
                    ? (effectiveSource == null || LanguageDetector.UNKNOWN.equals(effectiveSource)
                        ? "auto" : effectiveSource)
                    : sourceLanguage;
            String historyTarget = targetLanguage;

            try {
                CompletableFuture<TranslationResult> task = active.translate(text, listener, effectiveSource);
                currentTask = task;
                if (task == null) {
                    completeRequest(token, text, null, null, session, historySource, historyTarget);
                } else {
                    task.whenComplete((result, error) ->
                            completeRequest(token, text, result, error, session, historySource, historyTarget));
                }
            } catch (Exception e) {
                completeRequest(token, text, null, e, session, historySource, historyTarget);
            }
        }
        // 终态路径（缓存命中/短路/未初始化/引擎提交）的状态上报，统一在锁外执行。
        if (deferredStatus != null) {
            deferredStatus.run();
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
            invalidateOperationLocked();
        }
        selectionExecutor.shutdownNow();
    }

    private void submitSelectionRead(long sourceHwnd) {
        final long operation;
        final long session;
        synchronized (requestLock) {
            if (closed) {
                return;
            }
            operation = ++operationCounter;
            preparingSelection = true;
            session = latency.start();
            // Keep the source window focused until UIA and clipboard capture have finished.
        }

        try {
            selectionExecutor.execute(() -> {
                try {
                    synchronized (requestLock) {
                        if (closed || operation != operationCounter) {
                            latency.abandon(session);
                            return;
                        }
                    }
                    SelectionResult selection = sourceHwnd == 0L
                            ? selectionReader.readSelectedText()
                            : selectionReader.readSelectedText(sourceHwnd);
                    if (closed) {
                        latency.abandon(session);
                        return;
                    }
                    if (selection == null || !selection.isSuccess() || !selection.hasText()) {
                        String message = selection == null || selection.getError() == null
                                ? "未检测到选中文本"
                                : selection.getError();
                        showSelectionFailure(operation, message);
                        latency.abandon(session);
                        return;
                    }
                    String text = selection.getText();
                    if (selection.isTruncated()) {
                        log.info("选区文本已截断，长度={}", text.length());
                    }
                    translateText(text, session, operation);
                } catch (Exception e) {
                    if (!closed) {
                        log.warn("读取选区失败: {}", e.toString());
                        showSelectionFailure(operation, "读取选区失败: " + e.getMessage());
                    }
                    latency.abandon(session);
                }
            });
        } catch (RuntimeException e) {
            if (!closed) {
                log.warn("提交选区读取任务失败: {}", e.toString());
                showSelectionFailure(operation, "读取选区失败: " + e.getMessage());
            }
            latency.abandon(session);
        }
    }

    private void showSelectionFailure(long operation, String message) {
        synchronized (requestLock) {
            if (!closed && operation == operationCounter) {
                invalidateOperationLocked();
                log.warn("选区读取失败: {}", message);
                view.show("", message);
            }
        }
    }

    private void completeRequest(int token, String originalText, TranslationResult result, Throwable error,
                                 long session, String historySource, String historyTarget) {
        if (!isCurrent(token)) {
            latency.abandon(session);
            return;
        }
        boolean delivered = false;
        try {
            synchronized (requestLock) {
                if (!isCurrent(token)) {
                    return;
                }
                if (preparingSelection) {
                    if (error == null && result != null) {
                        cache.put(originalText, result);
                    }
                    return;
                }
            }
            if (error != null) {
                Throwable cause = unwrap(error);
                if (cause instanceof CancellationException) {
                    log.debug("翻译请求已取消");
                    return;
                }
                log.warn("翻译失败: {}", cause.toString());
                String message = userFacingMessage(cause);
                finishFailedStream(token, session, "翻译失败: " + message);
                statusReporter.failed(message);
                return;
            }
            if (result == null) {
                String message = "翻译未返回结果";
                finishFailedStream(token, session, message);
                statusReporter.failed(message);
                return;
            }
            synchronized (requestLock) {
                if (isCurrent(token) && !preparingSelection) {
                    cache.put(originalText, result);
                    view.completeStream(result.getTranslatedText(), session);
                    delivered = true;
                }
            }
            if (!delivered) {
                return;
            }
            // 只有确认结果仍属于当前请求才写历史：被 setEngine/setLanguages
            // 掐断取代的旧结果同样不得污染历史记录（与缓存/视图同一原则）。
            historyRecorder.record(result, historySource, historyTarget);
            statusReporter.result(result.getTranslatedText());
        } finally {
            clearCurrentTask(token);
            // 只统计成功路径：失败/取消的耗时受网络异常与用户行为支配，混进来会污染 P90。
            if (!delivered) {
                latency.abandon(session);
            }
        }
    }

    private void invalidateOperationLocked() {
        operationCounter++;
        preparingSelection = false;
        requestCounter.incrementAndGet();
        cancelCurrentRequestLocked();
        currentTask = null;
        inFlightText = "";
        currentStreamed.setLength(0);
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
                inFlightText = "";
            }
        }
    }

    private boolean isCurrent(int token) {
        return !closed && requestCounter.get() == token;
    }

    private void finishFailedStream(int token, long session, String message) {
        // 只结束原面板会话，不重新打开用户已关闭的窗口，也不计入成功耗时。
        latency.abandon(session);
        synchronized (requestLock) {
            if (isCurrent(token) && !preparingSelection) {
                view.completeStream(message, session);
            }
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

    private static boolean isAutoDetect(String language) {
        return language == null || language.isBlank()
                || "auto".equalsIgnoreCase(language.trim());
    }

    /**
     * 检测出的语言与目标语言是否可视为同一种语言（短路判定用）。
     *
     * <p>基础码 zh 无法区分简繁或纯汉字日文，不足以证明无需翻译。</p>
     */
    private static boolean sameLanguageForShortCircuit(String detected, String target) {
        if (detected == null || detected.isBlank() || target == null || target.isBlank()) {
            return false;
        }
        String d = detected.trim();
        String t = target.trim();
        if ("zh".equalsIgnoreCase(d)) {
            return false;
        }
        return d.equalsIgnoreCase(t);
    }

    /**
     * 原文是否含与检测主导语言不同的脚本（混排）。混排时即使主导语言 = 目标语言，
     * 另一脚本部分仍需翻译，不能短路。
     * 这里用最简单可靠的判定：排除检测主导语言的脚本后，是否还有非标点/数字字符。
     * 为避免依赖检测器内部细节，直接按码点范围粗筛。
     */
    private static boolean isMixedScript(String text, String dominantLanguage) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!isScriptOf(cp, dominantLanguage) && isSignificantCodePoint(Character.getType(cp))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSignificantCodePoint(int type) {
        // 与检测器的忽略集保持单一事实源（见 LanguageDetector.isIgnoredByDetection）：
        // 检测器忽略的字符不应被混排判定当成"另一语言的显著字符"，
        // 否则符号/数字混入会让短路永远失效。
        return !LanguageDetector.isIgnoredByDetection(type);
    }

    private static boolean isScriptOf(int cp, String language) {
        if ("zh".equalsIgnoreCase(language)) {
            return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0xF900 && cp <= 0xFAFF);
        }
        if ("ja".equalsIgnoreCase(language)) {
            return (cp >= 0x3040 && cp <= 0x309F) || (cp >= 0x30A0 && cp <= 0x30FF)
                    || (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0xFF66 && cp <= 0xFF9F);
        }
        if ("ko".equalsIgnoreCase(language)) {
            return (cp >= 0xAC00 && cp <= 0xD7AF) || (cp >= 0x1100 && cp <= 0x11FF) || (cp >= 0x3130 && cp <= 0x318F);
        }
        if ("ru".equalsIgnoreCase(language)) {
            return (cp >= 0x0400 && cp <= 0x04FF) || (cp >= 0x0500 && cp <= 0x052F);
        }
        if ("en".equalsIgnoreCase(language)) {
            return (cp >= 0x0041 && cp <= 0x005A) || (cp >= 0x0061 && cp <= 0x007A)
                    || (cp >= 0x00C0 && cp <= 0x024F) || (cp >= 0x1E00 && cp <= 0x1EFF);
        }
        // 未知语言按"不属于该脚本"处理：混排判定宁可保守（放弃短路），
        // 也不能把另一语言的字符当成主导语言脚本而错误短路。
        return false;
    }
}
