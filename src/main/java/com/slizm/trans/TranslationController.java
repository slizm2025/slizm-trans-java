package com.slizm.trans;

import com.slizm.trans.desktop.Panel;
import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.model.TranslationResult;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

public class TranslationController {
    private static final Logger log = LoggerFactory.getLogger(TranslationController.class);

    private final AtomicInteger requestCounter = new AtomicInteger();
    private volatile TranslationService service;
    private volatile CompletableFuture<?> currentTask;

    public TranslationController(TranslationService service) {
        this.service = service;
    }

    public void setService(TranslationService service) {
        this.service = service;
    }

    public void translate(String text) {
        cancelCurrentRequest();
        int token = requestCounter.incrementAndGet();
        showOnFx(text, "正在翻译...");

        TranslationService active = this.service;
        if (active == null) {
            showOnFx(text, "翻译服务未初始化");
            return;
        }

        currentTask = active.translate(text)
                .whenComplete((result, error) -> {
                    if (requestCounter.get() != token) {
                        return;
                    }
                    if (error != null) {
                        log.warn("翻译失败: {}", error.toString());
                        showOnFx(text, "翻译失败: " + rootMessage(error));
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
        showOnFx(result.getSourceText(), result.getTranslatedText());
    }

    private void showOnFx(String original, String translated) {
        if (Platform.isFxApplicationThread()) {
            Panel.show(original, translated);
        } else {
            Platform.runLater(() -> Panel.show(original, translated));
        }
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}