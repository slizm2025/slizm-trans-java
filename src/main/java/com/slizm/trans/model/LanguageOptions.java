package com.slizm.trans.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 语言下拉框的候选目录。
 *
 * <p>这里的代码与 {@code TranslationService} 的语言名称表保持一致，
 * 保证选中的每一项都能被翻译提示词准确描述，而不是把一段裸代码丢给模型。
 */
public final class LanguageOptions {
    public static final LanguageOption AUTO = new LanguageOption("auto", "自动检测");

    private static final List<LanguageOption> CONCRETE = List.of(
            new LanguageOption("zh-Hans", "简体中文"),
            new LanguageOption("zh-Hant", "繁體中文"),
            new LanguageOption("en", "English"),
            new LanguageOption("ja", "日本語"),
            new LanguageOption("ko", "한국어"),
            new LanguageOption("fr", "Français"),
            new LanguageOption("de", "Deutsch"),
            new LanguageOption("es", "Español"),
            new LanguageOption("ru", "Русский"));

    private static final List<LanguageOption> SOURCES;

    static {
        List<LanguageOption> sources = new ArrayList<>();
        sources.add(AUTO);
        sources.addAll(CONCRETE);
        SOURCES = List.copyOf(sources);
    }

    private LanguageOptions() {
    }

    /** 目标语言不含"自动检测"：译文必须有确定的落点。 */
    public static List<LanguageOption> targets() {
        return CONCRETE;
    }

    public static List<LanguageOption> sources() {
        return SOURCES;
    }

    /**
     * 按语言代码在候选中查找，忽略大小写。
     *
     * <p>找不到时返回一个以该代码为标签的条目，而不是回退到默认值——
     * 老配置里手写的代码不能因为换了下拉框就被静默改掉。
     */
    public static LanguageOption resolve(String code, List<LanguageOption> catalog) {
        String normalized = code == null ? "" : code.trim();
        for (LanguageOption option : catalog) {
            if (option.code().equalsIgnoreCase(normalized)) {
                return option;
            }
        }
        return normalized.isEmpty() ? catalog.get(0) : new LanguageOption(normalized, "自定义");
    }
}
