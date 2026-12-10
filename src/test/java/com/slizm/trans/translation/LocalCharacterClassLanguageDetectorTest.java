package com.slizm.trans.translation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalCharacterClassLanguageDetectorTest {

    private final LocalCharacterClassLanguageDetector detector = new LocalCharacterClassLanguageDetector();

    @Test
    void pureChineseDetectedAsZh() {
        assertEquals("zh", detector.detect("你好世界，这是一个测试"));
    }

    @Test
    void pureJapaneseWithKanaDetectedAsJa() {
        assertEquals("ja", detector.detect("こんにちは世界"));
    }

    @Test
    void katakanaOnlyDetectedAsJa() {
        assertEquals("ja", detector.detect("コンピュータ"));
    }

    @Test
    void pureKoreanDetectedAsKo() {
        assertEquals("ko", detector.detect("안녕하세요 세계"));
    }

    @Test
    void cyrillicScriptDoesNotProveRussian() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("Привет мир"));
    }

    @Test
    void latinScriptDoesNotProveEnglish() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("Hello world, this is a test."));
    }

    @Test
    void mixedChineseAndLatinFallsBackToModelDetection() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("你好世界你好世界你好世界你好世界 Hello"));
    }

    @Test
    void mixedLatinAndChineseFallsBackToModelDetection() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("Hello 你好 World 你好 Hello World"));
    }

    @Test
    void emptyStringReturnsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect(""));
    }

    @Test
    void nullReturnsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect(null));
    }

    @Test
    void purePunctuationReturnsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("...,,,!!!???"));
    }

    @Test
    void pureDigitsReturnsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("12345 67890"));
    }

    @Test
    void pureWhitespaceReturnsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("   \t\n  "));
    }

    @Test
    void sparseKanaInKanjiTextLeavesLanguageOpen() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("東京都の人口統計"));
    }

    @Test
    void cjkWithSufficientKanaDetectedAsJa() {
        // 假名占比 ≥ 30% → ja
        assertEquals("ja", detector.detect("本日は晴天なりのようです。テストです。"));
    }

    @Test
    void balancedMixedReturnsUnknown() {
        // 汉字 2 个 vs Latin 2 个（"Hi" + 标点被忽略）→ 各半，无法确信
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("你好 Hi"));
    }

    @Test
    void latinWithDiacriticsRemainsUnknown() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("Café résumé naïve façade"));
    }

    @Test
    void latinLanguagesMustNotBeGuessedFromScript() {
        for (String text : new String[]{"Bonjour le monde", "Hola mundo", "Guten Tag"}) {
            assertEquals(LanguageDetector.UNKNOWN, detector.detect(text), text);
        }
    }

    @Test
    void unsupportedScriptsAreNotDiscardedFromMixedText() {
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("\u0645\u0631\u062d\u0628\u0627\u4f60"));
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("Bonjour \u65e5\u672c\u8a9e\u304b\u306a"));
        assertEquals(LanguageDetector.UNKNOWN, detector.detect("\u041f\u0440\u0438\u0432\u0456\u0442"));
    }
}
