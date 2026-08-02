package com.slizm.trans.model;

/**
 * 一个可选语言。{@code code} 会写进配置并送入提示词，{@code label} 只用于界面显示。
 */
public record LanguageOption(String code, String label) {
}
