package com.slizm.trans.translation;

import com.slizm.trans.model.TranslationResult;

public interface HistoryRecorder {
    void record(TranslationResult result, String sourceLanguage, String targetLanguage);
}
