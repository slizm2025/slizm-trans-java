package com.slizm.trans.model;

import java.util.List;

/**
 * 内置提示词预设目录。
 *
 * <p>模板只描述"翻译风格与领域理解"，输出格式（是否带音标、解释、例句）与
 * 防提示注入的守卫指令由 {@code TranslationService} 统一追加，用户改坏模板
 * 也不会破坏结构化输出与安全性。
 */
public final class PromptPresets {
    /** 自定义预设的 id：模板正文存放在 {@code TranslationSettings#customPrompt}。 */
    public static final String CUSTOM_ID = "custom";

    public static final PromptPreset GENERAL = new PromptPreset(
            "general",
            "日常翻译",
            "You are a professional translator. {source} and translate all natural-language segments into {target}. "
                    + "Preserve only code, URLs, file paths, markup, numbers, and proper nouns when they truly should remain unchanged. "
                    + "For mixed Chinese-English input, translate both Chinese and English natural-language portions "
                    + "rather than following only the dominant language.");

    public static final PromptPreset DEV = new PromptPreset(
            "dev",
            "程序开发",
            "You are a senior software engineer translating technical content for developers. {source} and translate "
                    + "all natural-language segments into {target}. Interpret every term in its programming context: "
                    + "words such as build, commit, branch, thread, argument, dependency, token, handle or bug refer to "
                    + "software concepts, not everyday objects. Keep code identifiers, API names, language keywords, "
                    + "shell commands, file paths, log fragments and error codes exactly as they are. "
                    + "For mixed Chinese-English input, translate both Chinese and English natural-language portions "
                    + "rather than following only the dominant language.");

    private static final List<PromptPreset> BUILT_INS = List.of(GENERAL, DEV);

    private PromptPresets() {
    }

    public static List<PromptPreset> builtIns() {
        return BUILT_INS;
    }

    /** 未知 id 一律回退到日常翻译，老配置文件不会因为预设改名而报错。 */
    public static PromptPreset findById(String id) {
        String normalized = id == null ? "" : id.trim();
        for (PromptPreset preset : BUILT_INS) {
            if (preset.id().equalsIgnoreCase(normalized)) {
                return preset;
            }
        }
        return GENERAL;
    }

    /** 解析当前生效的模板：自定义且非空时用自定义，否则用内置（含未知 id 的回退）。 */
    public static String activeTemplate(String presetId, String customPrompt) {
        if (CUSTOM_ID.equalsIgnoreCase(presetId == null ? "" : presetId.trim())
                && customPrompt != null && !customPrompt.isBlank()) {
            return customPrompt.trim();
        }
        return findById(presetId).template();
    }
}
