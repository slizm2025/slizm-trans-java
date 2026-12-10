package com.slizm.trans.translation;

import java.util.HashMap;
import java.util.Map;

/**
 * 基于字符类（Unicode 脚本/块）的本地语言检测器。
 *
 * <p>零网络成本、可离线工作。统计各类脚本的非标点/数字字符占比，
 * 取主导脚本判定语言。无法判定（空串、纯标点、占比不足）时返回 {@code "unknown"}。</p>
 *
 * <p>拉丁/西里尔等共享脚本不能确定具体语言，返回 unknown 交给模型判断。
 * 纯 CJK（无假名）仅返回基础码 zh，不能证明简繁相同或无需翻译。</p>
 */
public final class LocalCharacterClassLanguageDetector implements LanguageDetector {

    @Override
    public String detect(String text) {
        if (text == null || text.isBlank()) {
            return UNKNOWN;
        }

        Map<String, Integer> counts = new HashMap<>();
        int kanaCount = 0;
        int cjkCount = 0;

        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int charLen = Character.charCount(codePoint);
            i += charLen;

            // 跳过标点、数字、空白、控制符、符号
            int type = Character.getType(codePoint);
            if (isIgnored(type)) {
                continue;
            }

            if (isCJKIdeograph(codePoint)) {
                cjkCount++;
                merge(counts, "zh");
                continue;
            }
            if (isHiragana(codePoint) || isKatakana(codePoint)) {
                kanaCount++;
                merge(counts, "ja");
                continue;
            }
            if (isHangul(codePoint)) {
                merge(counts, "ko");
                continue;
            }
            // Do not infer a natural language from a shared script or discard mixed-script evidence.
            return UNKNOWN;
        }

        if (counts.isEmpty()) {
            return UNKNOWN;
        }

        // CJK + 假名共存：若假名占比 ≥ 30%，判日文（日文天然含汉字）
        if (cjkCount > 0 && kanaCount > 0) {
            int cjkPlusKana = cjkCount + kanaCount;
            if (kanaCount >= cjkPlusKana * 0.3) {
                return "ja";
            }
            return UNKNOWN;
        }

        // 取主导脚本
        String dominant = null;
        int maxCount = 0;
        int total = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int count = entry.getValue();
            total += count;
            if (count > maxCount) {
                maxCount = count;
                dominant = entry.getKey();
            }
        }

        if (dominant == null || total == 0) {
            return UNKNOWN;
        }
        // 主导占比 ≤ 50% → 无法确信，返回 unknown
        if (maxCount * 2 <= total) {
            return UNKNOWN;
        }
        return dominant;
    }

    private static void merge(Map<String, Integer> counts, String key) {
        counts.merge(key, 1, Integer::sum);
    }

    private static boolean isIgnored(int type) {
        return LanguageDetector.isIgnoredByDetection(type);
    }

    private static boolean isCJKIdeograph(int codePoint) {
        return (codePoint >= 0x4E00 && codePoint <= 0x9FFF)
                || (codePoint >= 0x3400 && codePoint <= 0x4DBF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF);
    }

    private static boolean isHiragana(int codePoint) {
        return codePoint >= 0x3040 && codePoint <= 0x309F;
    }

    private static boolean isKatakana(int codePoint) {
        return codePoint >= 0x30A0 && codePoint <= 0x30FF
                || (codePoint >= 0xFF66 && codePoint <= 0xFF9F);
    }

    private static boolean isHangul(int codePoint) {
        return (codePoint >= 0xAC00 && codePoint <= 0xD7AF)
                || (codePoint >= 0x1100 && codePoint <= 0x11FF)
                || (codePoint >= 0x3130 && codePoint <= 0x318F);
    }

}
