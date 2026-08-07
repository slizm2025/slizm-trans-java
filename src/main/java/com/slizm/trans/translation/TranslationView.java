package com.slizm.trans.translation;

public interface TranslationView {
    void show(String originalText, String translatedText);

    void beginStream(String originalText);

    void appendStream(String delta);

    void restartStream();

    void completeStream(String fullText);
}
