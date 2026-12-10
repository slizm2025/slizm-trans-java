package com.slizm.trans.translation;

import com.slizm.trans.model.TranslationResult;

import java.util.concurrent.CompletableFuture;

public interface TranslationEngine {
    CompletableFuture<TranslationResult> translate(String text, Listener listener);

    /** Whether the original text alone satisfies this engine's output contract. */
    default boolean allowsSameLanguageEcho() {
        return true;
    }

    /**
     * 带上层独立检测出的源语言翻译。effectiveSourceLanguage 为 null/空时退回引擎默认行为。
     */
    default CompletableFuture<TranslationResult> translate(String text, Listener listener, String effectiveSourceLanguage) {
        return translate(text, listener);
    }

    interface Listener {
        void onDelta(String delta);

        void onRestart();
    }
}
