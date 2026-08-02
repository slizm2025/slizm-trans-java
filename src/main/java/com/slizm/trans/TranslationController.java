package com.slizm.trans;

import com.slizm.trans.desktop.Panel;
import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.infrastructure.pet.PetStatusClient;
import com.slizm.trans.infrastructure.storage.TranslationHistoryStore;
import com.slizm.trans.model.TranslationResult;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

public class TranslationController {
    private static final Logger log = LoggerFactory.getLogger(TranslationController.class);

    private final AtomicInteger requestCounter = new AtomicInteger();
    private final TranslationHistoryStore historyStore;
    private volatile TranslationService service;
    private volatile CompletableFuture<?> currentTask;
    private volatile String sourceLanguage = "";
    private volatile String targetLanguage = "";

    public TranslationController(TranslationService service, TranslationHistoryStore historyStore) {
        this.service = service;
        this.historyStore = historyStore;
    }

    public void setService(TranslationService service) {
        this.service = service;
    }

    /** 记录历史时需要知道当前语言配置，保存设置后由 AppModel 同步过来。 */
    public void setLanguages(String sourceLanguage, String targetLanguage) {
        this.sourceLanguage = sourceLanguage == null ? "" : sourceLanguage;
        this.targetLanguage = targetLanguage == null ? "" : targetLanguage;
    }

    public void translate(String text) {
        int token = requestCounter.incrementAndGet();
        cancelCurrentRequest();
        beginStreamOnFx(text);
        PetStatusClient.thinking();

        TranslationService active = this.service;
        if (active == null) {
            showOnFx(text, "翻译服务未初始化");
            PetStatusClient.failed("翻译服务未初始化");
            return;
        }

        // 增量回调在后台线程触发；token 校验保证旧请求的残余增量不会窜进新面板。
        TranslationService.StreamListener listener = new TranslationService.StreamListener() {
            @Override
            public void onDelta(String delta) {
                if (requestCounter.get() == token) {
                    Panel.appendStream(delta);
                }
            }

            @Override
            public void onRestart() {
                if (requestCounter.get() == token) {
                    Panel.restartStream();
                }
            }
        };

        currentTask = active.translate(text, listener)
                .whenComplete((result, error) -> {
                    if (requestCounter.get() != token) {
                        return;
                    }
                    if (error != null) {
                        Throwable cause = unwrap(error);
                        if (cause instanceof CancellationException) {
                            // 取消意味着已有新请求接手，不改桌宠状态
                            log.debug("翻译请求已取消");
                            return;
                        }
                        log.warn("翻译失败: {}", cause.toString());
                        String message = userFacingMessage(cause);
                        showOnFx(text, "翻译失败: " + message);
                        PetStatusClient.failed(message);
                        return;
                    }
                    showResult(result);
                });
    }

    public void cancelCurrentRequest() {
        CompletableFuture<?> task = currentTask;
        if (task != null) {
            task.cancel(true);
        }
    }

    private void showResult(TranslationResult result) {
        if (historyStore != null) {
            historyStore.record(result, sourceLanguage, targetLanguage);
        }
        Panel.completeStream(result.getTranslatedText());
        PetStatusClient.result(result.getTranslatedText());
    }

    private void showOnFx(String original, String translated) {
        if (Platform.isFxApplicationThread()) {
            Panel.show(original, translated);
        } else {
            Platform.runLater(() -> Panel.show(original, translated));
        }
    }

    private void beginStreamOnFx(String original) {
        if (Platform.isFxApplicationThread()) {
            Panel.beginStream(original);
        } else {
            Platform.runLater(() -> Panel.beginStream(original));
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null
                && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    static String userFacingMessage(Throwable error) {
        Throwable current = unwrap(error);
        String message = current.getMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        return current.getClass().getSimpleName();
    }
}
