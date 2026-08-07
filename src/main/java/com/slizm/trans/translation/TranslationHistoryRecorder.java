package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.storage.TranslationHistoryStore;
import com.slizm.trans.model.TranslationResult;

import java.util.Objects;

public final class TranslationHistoryRecorder implements HistoryRecorder {
    private final TranslationHistoryStore historyStore;

    public TranslationHistoryRecorder(TranslationHistoryStore historyStore) {
        this.historyStore = Objects.requireNonNull(historyStore, "historyStore");
    }

    @Override
    public void record(TranslationResult result, String sourceLanguage, String targetLanguage) {
        historyStore.record(result, sourceLanguage, targetLanguage);
    }
}
