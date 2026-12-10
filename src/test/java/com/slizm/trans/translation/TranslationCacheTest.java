package com.slizm.trans.translation;

import com.slizm.trans.model.TranslationResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationCacheTest {

    @Test
    void hitReturnsSameResultWithoutTouchingNetwork() {
        TranslationCache cache = new TranslationCache(true, 8);
        cache.put("hello", result("hello", "你好"));

        assertEquals("你好", cache.get("hello").getTranslatedText());
        assertEquals(1, cache.size());
    }

    @Test
    void normalizationPreservesWhitespaceAndCase() {
        TranslationCache cache = new TranslationCache(true, 8);
        cache.put("hello   world", result("hello   world", "你好，世界"));

        assertNull(cache.get("hello world"));
        cache.put("- one\r\n- two", result("- one\r\n- two", "list"));
        assertEquals("list", cache.get("- one\n- two").getTranslatedText());
        assertNull(cache.get("- one - two"));
        assertNull(cache.get("- one\n  - two"));
        // 大小写是译文的一部分，不能归一化掉
        assertNull(cache.get("API"));
        cache.put("API", result("API", "应用程序接口"));
        assertNull(cache.get("api"));
    }

    @Test
    void fingerprintChangeInvalidatesEverything() {
        TranslationCache cache = new TranslationCache(true, 8);
        cache.setFingerprint("model-a|en|zh-Hans");
        cache.put("hello", result("hello", "你好"));
        assertEquals(1, cache.size());

        // 换模型：同一段原文的译文不可复用
        cache.setFingerprint("model-b|en|zh-Hans");
        assertEquals(0, cache.size());
        assertNull(cache.get("hello"));
    }

    @Test
    void sameFingerprintKeepsEntries() {
        TranslationCache cache = new TranslationCache(true, 8);
        cache.setFingerprint("stable");
        cache.put("hello", result("hello", "你好"));

        cache.setFingerprint("stable");

        assertEquals(1, cache.size(), "保存设置但未改动配置时缓存应保留");
    }

    @Test
    void evictsLeastRecentlyUsedEntry() {
        TranslationCache cache = new TranslationCache(true, 3);
        cache.put("a", result("a", "甲"));
        cache.put("b", result("b", "乙"));
        cache.put("c", result("c", "丙"));

        // 读一次 a，把 b 挤到最久未用
        cache.get("a");
        cache.put("d", result("d", "丁"));

        assertEquals(3, cache.size());
        assertNull(cache.get("b"), "超出容量时应淘汰最久未用的条目");
        assertEquals("甲", cache.get("a").getTranslatedText());
        assertEquals("丙", cache.get("c").getTranslatedText());
        assertEquals("丁", cache.get("d").getTranslatedText());
    }

    @Test
    void disabledCacheStoresNothing() {
        TranslationCache cache = new TranslationCache(false, 8);

        cache.put("hello", result("hello", "你好"));

        assertEquals(0, cache.size());
        assertNull(cache.get("hello"));
        assertFalse(cache.isEnabled());
    }

    @Test
    void clearDropsEntriesButKeepsFingerprint() {
        TranslationCache cache = new TranslationCache(true, 8);
        cache.setFingerprint("fp");
        cache.put("hello", result("hello", "你好"));

        cache.clear();

        assertEquals(0, cache.size());
        assertEquals("fp", cache.fingerprint());
    }

    @Test
    void maxEntriesIsClamped() {
        assertEquals(TranslationCache.MIN_MAX_ENTRIES, new TranslationCache(true, 0).maxEntries());
        assertEquals(TranslationCache.MAX_MAX_ENTRIES, new TranslationCache(true, 999_999).maxEntries());
    }

    private static TranslationResult result(String source, String translated) {
        return new TranslationResult(source, translated, "test-model");
    }
}
