package com.slizm.trans.model;

/**
 * 一套翻译提示词预设。{@code template} 中的 {source} 会被替换为源语言指令，
 * {target} 会被替换为目标语言描述；输出格式与防注入指令由服务层统一追加。
 */
public record PromptPreset(String id, String displayName, String template) {
}
