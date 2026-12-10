package com.slizm.trans.infrastructure.storage;

import java.util.LinkedHashMap;
import java.util.Map;

public interface SecretStore {
    /**
     * Legacy single-key compatibility API.
     *
     * <p><b>并发提示</b>：下列默认方法是「读全量 → 改 Map → 写全量」，
     * 不是原子更新；并发调用会互相覆盖。调用方应串行化（设置保存与 Key 迁移
     * 目前都在同一条 UI 路径上串行发生，故未加锁）。
     */
    default void saveApiKey(String apiKey) throws Exception {
        Map<String, String> keys = loadApiKeys();
        keys.put("default", apiKey == null ? "" : apiKey);
        saveApiKeys(keys);
    }

    /** Legacy single-key compatibility API. */
    default String loadApiKey() throws Exception {
        Map<String, String> keys = loadApiKeys();
        String value = keys.get("default");
        if (value == null) {
            value = keys.get("legacy-default");
        }
        if (value == null && keys.size() == 1) {
            value = keys.values().iterator().next();
        }
        return value == null ? "" : value;
    }

    /** Legacy clear operation. */
    default void clear() throws Exception {
        saveApiKeys(new LinkedHashMap<>());
    }

    Map<String, String> loadApiKeys() throws Exception;

    void saveApiKeys(Map<String, String> apiKeys) throws Exception;

    default String loadApiKey(String profileId) throws Exception {
        if (profileId == null || profileId.isBlank()) {
            return "";
        }
        String value = loadApiKeys().get(profileId);
        return value == null ? "" : value;
    }

    default void saveApiKey(String profileId, String apiKey) throws Exception {
        Map<String, String> keys = loadApiKeys();
        keys.put(profileId, apiKey == null ? "" : apiKey);
        saveApiKeys(keys);
    }

    default void deleteApiKey(String profileId) throws Exception {
        Map<String, String> keys = loadApiKeys();
        keys.remove(profileId);
        saveApiKeys(keys);
    }
}
