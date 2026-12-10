package com.slizm.trans.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public class TranslationSettings {
    public static final TranslationSettings DEFAULT = new TranslationSettings(
            "https://api.openai.com/v1",
            "gpt-4o-mini",
            "zh-Hans",
            "auto",
            "ALT+D"
    );

    /** Legacy resolved endpoint retained for old JSON files and service callers. */
    private String baseURL;
    /** Legacy global model field kept for loading pre-profile settings files. */
    private String modelName;
    /** Model copied into newly created API profiles; existing profiles keep their own model. */
    private String defaultModelName;
    private String targetLanguage;
    private String sourceLanguage;
    private String hotkey;
    private boolean doubleAltEnabled;
    private List<ApiProfile> apiProfiles = new ArrayList<>();
    private String activeApiProfileId;
    // 提示词：内置预设 id（general/dev）或 custom；自定义正文单独保存，切回内置也不丢。
    private String promptPreset = "general";
    private String customPrompt = "";
    // 输出选项：默认全关，只输出最基本的译文。
    private boolean showPhonetic;
    private boolean showExplanation;
    private boolean showExamples;

    // 取词选项：UIA 门控未发现选区时允许 Ctrl+C 剪贴板兜底（默认关闭，保守起步；
    // 配合按窗口类学习的策略记忆，见 SelectionStrategyMemory）。
    private boolean clipboardFallbackOnUiaMiss;
    // 本地 HTTP 选词入口：外部程序（SnipDo 等）POST 选中文本到 127.0.0.1。
    // 只绑回环地址，不外发数据，默认开启以支持划词工具开箱即用。
    private boolean selectionHttpEnabled = true;
    private int selectionHttpPort = 62107;
    /** 可选访问令牌：非空时要求请求头 X-Slizm-Token 匹配。 */
    private String selectionHttpToken = "";

    public TranslationSettings() {
        this(DEFAULT.baseURL, DEFAULT.modelName, DEFAULT.targetLanguage, DEFAULT.sourceLanguage, DEFAULT.hotkey);
    }

    public TranslationSettings(String baseURL, String modelName, String targetLanguage, String sourceLanguage, String hotkey) {
        this.baseURL = baseURL;
        this.modelName = modelName;
        this.defaultModelName = modelName;
        this.targetLanguage = targetLanguage;
        this.sourceLanguage = sourceLanguage;
        this.hotkey = hotkey;
        ApiProfile profile = new ApiProfile(ApiProfile.DEFAULT_ID, ApiProfile.DEFAULT_NAME, baseURL, modelName);
        this.apiProfiles.add(profile);
        this.activeApiProfileId = profile.getId();
    }

    public static TranslationSettings defaults() {
        return DEFAULT.copy();
    }

    public TranslationSettings copy() {
        TranslationSettings copy = new TranslationSettings(baseURL, modelName, targetLanguage, sourceLanguage, hotkey);
        copy.apiProfiles = new ArrayList<>();
        for (ApiProfile profile : apiProfiles) {
            copy.apiProfiles.add(profile.copy());
        }
        copy.activeApiProfileId = activeApiProfileId;
        copy.defaultModelName = defaultModelName;
        copy.promptPreset = promptPreset;
        copy.customPrompt = customPrompt;
        copy.showPhonetic = showPhonetic;
        copy.showExplanation = showExplanation;
        copy.showExamples = showExamples;
        copy.doubleAltEnabled = doubleAltEnabled;
        copy.clipboardFallbackOnUiaMiss = clipboardFallbackOnUiaMiss;
        copy.selectionHttpEnabled = selectionHttpEnabled;
        copy.selectionHttpPort = selectionHttpPort;
        copy.selectionHttpToken = selectionHttpToken;
        return copy;
    }

    public void validate() {
        requireNonBlank(targetLanguage, "Target Language");
        requireNonBlank(sourceLanguage, "Source Language");
        requireNonBlank(hotkey, "Hotkey");
        if (apiProfiles == null || apiProfiles.isEmpty()) {
            throw new IllegalArgumentException("至少需要保留一个 API 配置组");
        }
        ensureApiProfiles();
        requireNonBlank(defaultModelName, "新增配置默认模型");
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (ApiProfile profile : apiProfiles) {
            if (profile == null) {
                throw new IllegalArgumentException("API 配置组不能为空");
            }
            profile.validate();
            if (!ids.add(profile.getId())) {
                throw new IllegalArgumentException("API 配置组 ID 重复");
            }
            String normalizedName = profile.getName().trim().toLowerCase(Locale.ROOT);
            if (!names.add(normalizedName)) {
                throw new IllegalArgumentException("API 配置组名称不能重复: " + profile.getName());
            }
        }
        if (activeApiProfileId == null || !ids.contains(activeApiProfileId)) {
            throw new IllegalArgumentException("当前 API 配置组不存在");
        }
        baseURL = activeApiProfile().getBaseURL();
        modelName = activeApiProfile().getModelName();
        requireNonBlank(modelName, "Model Name");
        if (!"auto".equalsIgnoreCase(sourceLanguage)
                && sourceLanguage.equalsIgnoreCase(targetLanguage)) {
            throw new IllegalArgumentException("Source Language 和 Target Language 不能相同");
        }
        if (PromptPresets.CUSTOM_ID.equalsIgnoreCase(promptPreset == null ? "" : promptPreset)
                && (customPrompt == null || customPrompt.isBlank())) {
            throw new IllegalArgumentException("自定义提示词不能为空");
        }
        if (selectionHttpEnabled && (selectionHttpPort < 1 || selectionHttpPort > 65535)) {
            throw new IllegalArgumentException("本地选词端口必须在 1-65535 之间");
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
    }

    public String getBaseURL() {
        ApiProfile active = activeApiProfile();
        return active == null ? baseURL : active.getBaseURL();
    }

    public void setBaseURL(String baseURL) {
        this.baseURL = baseURL == null ? null : baseURL.trim();
        ApiProfile active = activeApiProfile();
        if (active != null) {
            active.setBaseURL(this.baseURL);
        }
    }

    public String getModelName() {
        ApiProfile active = activeApiProfile();
        return active == null ? modelName : active.getModelName();
    }

    public void setModelName(String modelName) {
        this.modelName = modelName == null ? null : modelName.trim();
        ApiProfile active = activeApiProfile();
        if (active != null) {
            active.setModelName(this.modelName);
        }
    }

    public String getDefaultModelName() {
        return defaultModelName;
    }

    public void setDefaultModelName(String defaultModelName) {
        this.defaultModelName = defaultModelName == null ? null : defaultModelName.trim();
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

    public List<ApiProfile> getApiProfiles() {
        List<ApiProfile> copy = new ArrayList<>();
        if (apiProfiles != null) {
            for (ApiProfile profile : apiProfiles) {
                copy.add(profile == null ? null : profile.copy());
            }
        }
        return copy;
    }

    public void setApiProfiles(List<ApiProfile> apiProfiles) {
        this.apiProfiles = new ArrayList<>();
        if (apiProfiles != null) {
            for (ApiProfile profile : apiProfiles) {
                this.apiProfiles.add(profile == null ? null : profile.copy());
            }
        }
    }

    public String getActiveApiProfileId() {
        return activeApiProfileId;
    }

    public void setActiveApiProfileId(String activeApiProfileId) {
        this.activeApiProfileId = activeApiProfileId == null ? null : activeApiProfileId.trim();
    }

    public ApiProfile activeApiProfile() {
        if (apiProfiles == null || activeApiProfileId == null) {
            return null;
        }
        for (ApiProfile profile : apiProfiles) {
            if (profile != null && activeApiProfileId.equals(profile.getId())) {
                return profile;
            }
        }
        return null;
    }

    /** Convert a legacy settings object into the first named profile. */
    public void migrateLegacyProfile() {
        String legacyUrl = baseURL;
        ApiProfile profile = ApiProfile.legacyProfile(legacyUrl, modelName);
        apiProfiles = new ArrayList<>();
        apiProfiles.add(profile);
        activeApiProfileId = profile.getId();
        baseURL = profile.getBaseURL();
        if (defaultModelName == null || defaultModelName.isBlank()) {
            defaultModelName = profile.getModelName();
        }
    }

    /** Ensure newly created/default settings always have one selectable profile. */
    public void ensureApiProfiles() {
        if (apiProfiles == null || apiProfiles.isEmpty()) {
            ApiProfile profile = new ApiProfile(ApiProfile.DEFAULT_ID, ApiProfile.DEFAULT_NAME, baseURL,
                    legacyModelName());
            apiProfiles = new ArrayList<>();
            apiProfiles.add(profile);
            activeApiProfileId = profile.getId();
        } else {
            if (defaultModelName == null || defaultModelName.isBlank()) {
                defaultModelName = legacyModelName();
            }
            String fallbackModel = legacyModelName();
            for (ApiProfile profile : apiProfiles) {
                if (profile != null && (profile.getModelName() == null || profile.getModelName().isBlank())) {
                    profile.setModelName(fallbackModel);
                }
            }
        }
        if (activeApiProfile() == null) {
            activeApiProfileId = apiProfiles.get(0).getId();
        }
    }

    private String legacyModelName() {
        return modelName == null || modelName.isBlank() ? ApiProfile.DEFAULT_MODEL_NAME : modelName.trim();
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

    public boolean isDoubleAltEnabled() {
        return doubleAltEnabled;
    }

    public void setDoubleAltEnabled(boolean doubleAltEnabled) {
        this.doubleAltEnabled = doubleAltEnabled;
    }

    public boolean isClipboardFallbackOnUiaMiss() {
        return clipboardFallbackOnUiaMiss;
    }

    public void setClipboardFallbackOnUiaMiss(boolean clipboardFallbackOnUiaMiss) {
        this.clipboardFallbackOnUiaMiss = clipboardFallbackOnUiaMiss;
    }

    public boolean isSelectionHttpEnabled() {
        return selectionHttpEnabled;
    }

    public void setSelectionHttpEnabled(boolean selectionHttpEnabled) {
        this.selectionHttpEnabled = selectionHttpEnabled;
    }

    public int getSelectionHttpPort() {
        return selectionHttpPort;
    }

    public void setSelectionHttpPort(int selectionHttpPort) {
        this.selectionHttpPort = selectionHttpPort;
    }

    public String getSelectionHttpToken() {
        return selectionHttpToken;
    }

    public void setSelectionHttpToken(String selectionHttpToken) {
        this.selectionHttpToken = selectionHttpToken == null ? "" : selectionHttpToken.trim();
    }

    /** 是否有任一输出扩展开启：决定服务层追加"仅返回译文"还是结构化输出指令。 */
    public boolean hasExtendedOutput() {
        return showPhonetic || showExplanation || showExamples;
    }

    public String normalizedBaseUrl() {
        ApiProfile active = activeApiProfile();
        if (active != null) {
            return active.normalizedBaseUrl();
        }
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
                && Objects.equals(defaultModelName, that.defaultModelName)
                && Objects.equals(targetLanguage, that.targetLanguage)
                && Objects.equals(sourceLanguage, that.sourceLanguage)
                && Objects.equals(hotkey, that.hotkey)
                && Objects.equals(apiProfiles, that.apiProfiles)
                && Objects.equals(activeApiProfileId, that.activeApiProfileId)
                && Objects.equals(promptPreset, that.promptPreset)
                && Objects.equals(customPrompt, that.customPrompt)
                && showPhonetic == that.showPhonetic
                && showExplanation == that.showExplanation
                && showExamples == that.showExamples
                && doubleAltEnabled == that.doubleAltEnabled
                && clipboardFallbackOnUiaMiss == that.clipboardFallbackOnUiaMiss
                && selectionHttpEnabled == that.selectionHttpEnabled
                && selectionHttpPort == that.selectionHttpPort
                && Objects.equals(selectionHttpToken, that.selectionHttpToken);
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseURL, modelName, defaultModelName, targetLanguage, sourceLanguage, hotkey,
                apiProfiles, activeApiProfileId, promptPreset, customPrompt,
                showPhonetic, showExplanation, showExamples,
                doubleAltEnabled, clipboardFallbackOnUiaMiss, selectionHttpEnabled, selectionHttpPort, selectionHttpToken);
    }
}
