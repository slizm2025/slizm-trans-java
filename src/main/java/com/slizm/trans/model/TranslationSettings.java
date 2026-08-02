package com.slizm.trans.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Objects;

@JsonIgnoreProperties(ignoreUnknown = true)
public class TranslationSettings {
    public static final TranslationSettings DEFAULT = new TranslationSettings(
            "https://api.openai.com/v1",
            "gpt-4o-mini",
            "zh-Hans",
            "auto",
            "ALT+D"
    );

    private String baseURL;
    private String modelName;
    private String targetLanguage;
    private String sourceLanguage;
    private String hotkey;

    public TranslationSettings() {
        this(DEFAULT.baseURL, DEFAULT.modelName, DEFAULT.targetLanguage, DEFAULT.sourceLanguage, DEFAULT.hotkey);
    }

    public TranslationSettings(String baseURL, String modelName, String targetLanguage, String sourceLanguage, String hotkey) {
        this.baseURL = baseURL;
        this.modelName = modelName;
        this.targetLanguage = targetLanguage;
        this.sourceLanguage = sourceLanguage;
        this.hotkey = hotkey;
    }

    public static TranslationSettings defaults() {
        return DEFAULT.copy();
    }

    public TranslationSettings copy() {
        return new TranslationSettings(baseURL, modelName, targetLanguage, sourceLanguage, hotkey);
    }

    public void validate() {
        requireNonBlank(baseURL, "API Base URL");
        requireNonBlank(modelName, "Model Name");
        requireNonBlank(targetLanguage, "Target Language");
        requireNonBlank(sourceLanguage, "Source Language");
        requireNonBlank(hotkey, "Hotkey");
        if (!baseURL.startsWith("http://") && !baseURL.startsWith("https://")) {
            throw new IllegalArgumentException("API Base URL 必须以 http:// 或 https:// 开头");
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
    }

    public String getBaseURL() {
        return baseURL;
    }

    public void setBaseURL(String baseURL) {
        this.baseURL = baseURL == null ? null : baseURL.trim();
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName == null ? null : modelName.trim();
    }

    public String getTargetLanguage() {
        return targetLanguage;
    }

    public void setTargetLanguage(String targetLanguage) {
        this.targetLanguage = targetLanguage == null ? null : targetLanguage.trim();
    }

    public String getSourceLanguage() {
        return sourceLanguage;
    }

    public void setSourceLanguage(String sourceLanguage) {
        this.sourceLanguage = sourceLanguage == null ? null : sourceLanguage.trim();
    }

    public String getHotkey() {
        return hotkey;
    }

    public void setHotkey(String hotkey) {
        this.hotkey = hotkey == null ? null : hotkey.trim().toUpperCase();
    }

    public String normalizedBaseUrl() {
        if (baseURL == null) {
            return "";
        }
        String value = baseURL.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TranslationSettings that)) {
            return false;
        }
        return Objects.equals(baseURL, that.baseURL)
                && Objects.equals(modelName, that.modelName)
                && Objects.equals(targetLanguage, that.targetLanguage)
                && Objects.equals(sourceLanguage, that.sourceLanguage)
                && Objects.equals(hotkey, that.hotkey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseURL, modelName, targetLanguage, sourceLanguage, hotkey);
    }
}