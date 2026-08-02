package com.slizm.trans.model;

public class TranslationResult {
    private final String sourceText;
    private final String translatedText;
    private final String modelName;

    public TranslationResult(String sourceText, String translatedText, String modelName) {
        this.sourceText = sourceText;
        this.translatedText = translatedText;
        this.modelName = modelName;
    }

    public String getSourceText() {
        return sourceText;
    }

    public String getTranslatedText() {
        return translatedText;
    }

    public String getModelName() {
        return modelName;
    }
}