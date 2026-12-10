package com.slizm.trans.translation;

import com.slizm.trans.model.TranslationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 译文 LRU 缓存：同一段原文在同一套配置下的译文可以直接回放，省掉一整次网络往返与模型推理。
 *
 * <p>缓存键 = 配置指纹 + 归一化原文。指纹由调用方（{@code AppModel}）按
 * baseUrl / model / 源语言 / 目标语言 / 预设 / 自定义提示词摘要 / 输出选项 / API Key 摘要拼出，
 * 任意一项变化即整体失效——跨模型、跨语言、跨预设的译文不可互用。
 *
 * <p>所有可变状态由内部的 {@code entries} 监视器保护；{@code TranslationFlow} 额外用
 * requestLock 串行化，两层锁不构成环（本类不回调外部）。
 */
public final class TranslationCache {
    private static final Logger log = LoggerFactory.getLogger(TranslationCache.class);

    /** 置为 false 可完全关闭译文缓存（排障用）。 */
    public static final String ENABLED_PROPERTY = "slizm.trans.cache.enabled";
    /** 缓存容量上限，默认 400，规范建议区间 300–500。 */
    public static final String MAX_ENTRIES_PROPERTY = "slizm.trans.cache.maxEntries";

    static final int DEFAULT_MAX_ENTRIES = 400;
    static final int MIN_MAX_ENTRIES = 1;
    static final int MAX_MAX_ENTRIES = 5000;

    /** 指纹与正文的分隔符：选用正文中不可能出现的控制字符，避免拼接歧义。 */
    private static final char SEPARATOR = '\u0000';

    private final boolean enabled;
    private final int maxEntries;
    private final Map<String, TranslationResult> entries;
    private volatile String fingerprint = "";

    public TranslationCache() {
        this(readEnabled(), readMaxEntries());
    }

    TranslationCache(boolean enabled, int maxEntries) {
        this.enabled = enabled;
        this.maxEntries = Math.max(MIN_MAX_ENTRIES, Math.min(MAX_MAX_ENTRIES, maxEntries));
        this.entries = new LinkedHashMap<String, TranslationResult>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TranslationResult> eldest) {
                return size() > TranslationCache.this.maxEntries;
            }
        };
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int maxEntries() {
        return maxEntries;
    }

    public String fingerprint() {
        return fingerprint;
    }

    /** 配置指纹变化即整体失效；相同指纹重复设置不清空（保存设置但未改动时缓存仍在）。 */
    public void setFingerprint(String newFingerprint) {
        String value = newFingerprint == null ? "" : newFingerprint;
        synchronized (entries) {
            if (!fingerprint.equals(value)) {
                fingerprint = value;
                entries.clear();
            }
        }
    }

    public TranslationResult get(String text) {
        if (!enabled) {
            return null;
        }
        synchronized (entries) {
            return entries.get(key(fingerprint, text));
        }
    }

    public void put(String text, TranslationResult result) {
        if (!enabled || result == null) {
            return;
        }
        synchronized (entries) {
            entries.put(key(fingerprint, text), result);
        }
    }

    public void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }

    public int size() {
        synchronized (entries) {
            return entries.size();
        }
    }

    /**
     * 仅统一换行符，保留代码缩进、段落和 Markdown 空格。
     */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String key(String fingerprint, String text) {
        return fingerprint + SEPARATOR + normalize(text);
    }

    private static boolean readEnabled() {
        String value = System.getProperty(ENABLED_PROPERTY);
        if (value == null || value.isBlank()) {
            return true;
        }
        return !"false".equalsIgnoreCase(value.trim());
    }

    private static int readMaxEntries() {
        String value = System.getProperty(MAX_ENTRIES_PROPERTY);
        if (value == null || value.isBlank()) {
            return DEFAULT_MAX_ENTRIES;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            log.warn("{} 不是合法整数，回退到默认容量 {}: {}", MAX_ENTRIES_PROPERTY, DEFAULT_MAX_ENTRIES, value);
            return DEFAULT_MAX_ENTRIES;
        }
    }
}
