package com.slizm.trans.translation;

/**
 * 源语言检测器。用户选择「自动检测」时提供保守的语言判断；
 * 无法确定时返回 unknown，继续由模型自动检测。
 *
 * <p>实现应返回与 {@link com.slizm.trans.model.LanguageOptions} 一致的语言代码
 *（zh-Hans / ja / ko / ru / en 等），无法判定时返回 {@code "unknown"}。</p>
 */
public interface LanguageDetector {
    String UNKNOWN = "unknown";

    /**
     * 检测文本语言。永不返回 null。
     *
     * @param text 待检测文本，可为空
     * @return 语言代码或 "unknown"
     */
    String detect(String text);

    /**
     * 检测时忽略的字符类型（标点、数字、空白、符号等）。
     * 这是检测器与 {@code TranslationFlow} 混排判定共用的单一事实源：
     * 两边各写一份必然漂移，漂移会造成短路判定与检测结果互相矛盾。
     */
    static boolean isIgnoredByDetection(int type) {
        return type == Character.SPACE_SEPARATOR
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.DECIMAL_DIGIT_NUMBER
                || type == Character.OTHER_NUMBER
                // 标点全族按类别值显式覆盖：DASH(20)/START(21)/END(22)/
                // CONNECTOR(23)/OTHER(24) 是连续区间，引号(29/30)不在其中，
                // 必须单独列出——否则 "state-of-the-art"、带引号/括号的文本
                // 会被 isMixedScript 误判为混排，短路优化对它们永远失效。
                || type >= Character.DASH_PUNCTUATION && type <= Character.OTHER_PUNCTUATION
                || type >= Character.INITIAL_QUOTE_PUNCTUATION && type <= Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.CONTROL
                || type == Character.FORMAT
                || type == Character.SURROGATE
                || type >= Character.MATH_SYMBOL && type <= Character.OTHER_SYMBOL;
    }
}
