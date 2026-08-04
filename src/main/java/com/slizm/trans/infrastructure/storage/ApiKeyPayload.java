package com.slizm.trans.infrastructure.storage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.slizm.trans.model.ApiProfile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Encodes the logical profile-id-to-key map used by platform secret stores. */
final class ApiKeyPayload {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private ApiKeyPayload() {
    }

    static byte[] encode(Map<String, String> apiKeys) throws Exception {
        Map<String, String> normalized = new LinkedHashMap<>();
        if (apiKeys != null) {
            for (Map.Entry<String, String> entry : apiKeys.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank()) {
                    normalized.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }
        return MAPPER.writeValueAsString(normalized).getBytes(StandardCharsets.UTF_8);
    }

    static Map<String, String> decode(byte[] payload) throws Exception {
        if (payload == null || payload.length == 0) {
            return new LinkedHashMap<>();
        }
        String text = new String(payload, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return new LinkedHashMap<>();
        }
        if (!text.startsWith("{")) {
            // Legacy stores contained one raw API Key. Keep it associated with the
            // deterministic migration id until the next successful save.
            Map<String, String> legacy = new LinkedHashMap<>();
            legacy.put(ApiProfile.LEGACY_ID, text);
            return legacy;
        }
        Map<String, String> decoded = MAPPER.readValue(text,
                new TypeReference<Map<String, String>>() {
                });
        return decoded == null ? new LinkedHashMap<>() : new LinkedHashMap<>(decoded);
    }
}
