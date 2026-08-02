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
    // 提示词：内置预设 id（general/dev）或 custom；自定义正文单独保存，切回内置也不丢。
    private String promptPreset = "general";
    private String customPrompt = "";
    // 输出选项：默认全关，只输出最基本的译文。
    private boolean showPhonetic;
    private boolean showExplanation;
    private boolean showExamples;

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
        TranslationSettings copy = new TranslationSettings(baseURL, modelName, targetLanguage, sourceLanguage, hotkey);
        copy.promptPreset = promptPreset;
        copy.customPrompt = customPrompt;
        copy.showPhonetic = showPhonetic;
        copy.showExplanation = showExplanation;
        copy.showExamples = showExamples;
        return copy;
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
        if (!"auto".equalsIgnoreCase(sourceLanguage)
                && sourceLanguage.equalsIgnoreCase(targetLanguage)) {
            throw new IllegalArgumentException("Source Language 和 Target Language 不能相同");
        }
        if (PromptPresets.CUSTOM_ID.equalsIgnoreCase(promptPreset == null ? "" : promptPreset)
                && (customPrompt == null || customPrompt.isBlank())) {
            throw new IllegalArgumentException("自定义提示词不能为空");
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

    public String getPromptPreset() {
        return promptPreset;
    }

    public void setPromptPreset(String promptPreset) {
        // 空值回退到默认预设，老配置文件缺字段时不至于进入非法状态。
        this.promptPreset = promptPreset == null || promptPreset.isBlank() ? "general" : promptPreset.trim();
    }

    public String getCustomPrompt() {
        return customPrompt;
    }

    public void setCustomPrompt(String customPrompt) {
        this.customPrompt = customPrompt == null ? "" : customPrompt.trim();
    }

    public boolean isShowPhonetic() {
        return showPhonetic;
    }

    public void setShowPhonetic(boolean showPhonetic) {
        this.showPhonetic = showPhonetic;
    }

    public boolean isShowExplanation() {
        return showExplanation;
    }

    public void setShowExplanation(boolean showExplanation) {
        this.showExplanation = showExplanation;
    }

    public boolean isShowExamples() {
        return showExamples;
    }

    public void setShowExamples(boolean showExamples) {
        this.showExamples = showExamples;
    }

    /** 是否有任一输出扩展开启：决定服务层追加"仅返回译文"还是结构化输出指令。 */
    public boolean hasExtendedOutput() {
        return showPhonetic || showExplanation || showExamples;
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
                && Objects.equals(hotkey, that.hotkey)
                && Objects.equals(promptPreset, that.promptPreset)
                && Objects.equals(customPrompt, that.customPrompt)
                && showPhonetic == that.showPhonetic
                && showExplanation == that.showExplanation
                && showExamples == that.showExamples;
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseURL, modelName, targetLanguage, sourceLanguage, hotkey,
                promptPreset, customPrompt, showPhonetic, showExplanation, showExamples);
    }
}
