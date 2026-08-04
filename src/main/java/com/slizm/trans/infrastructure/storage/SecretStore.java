package com.slizm.trans.infrastructure.storage;

import java.util.LinkedHashMap;
import java.util.Map;

public interface SecretStore {
    /** Legacy single-key compatibility API. */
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
