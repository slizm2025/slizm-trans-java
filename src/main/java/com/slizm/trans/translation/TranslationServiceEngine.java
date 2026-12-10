package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.model.TranslationResult;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

public final class TranslationServiceEngine implements TranslationEngine {
    private final TranslationService service;

    public TranslationServiceEngine(TranslationService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @Override
    public boolean allowsSameLanguageEcho() {
        return service.allowsSameLanguageEcho();
    }

    @Override
    public CompletableFuture<TranslationResult> translate(String text, Listener listener) {
        return translate(text, listener, null);
    }

    @Override
    public CompletableFuture<TranslationResult> translate(String text, Listener listener, String effectiveSourceLanguage) {
        TranslationService.StreamListener bridge = listener == null ? null : new TranslationService.StreamListener() {
            @Override
            public void onDelta(String delta) {
                listener.onDelta(delta);
            }

            @Override
            public void onRestart() {
                listener.onRestart();
            }
        };
        return service.translate(text, bridge, effectiveSourceLanguage);
    }
}
