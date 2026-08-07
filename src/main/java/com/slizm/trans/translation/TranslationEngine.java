package com.slizm.trans.translation;

import com.slizm.trans.model.TranslationResult;

import java.util.concurrent.CompletableFuture;

public interface TranslationEngine {
    CompletableFuture<TranslationResult> translate(String text, Listener listener);

    interface Listener {
        void onDelta(String delta);

        void onRestart();
    }
}
