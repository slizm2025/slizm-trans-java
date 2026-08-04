package com.slizm.trans.infrastructure.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FileSecretStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void storesAndLoadsIndependentProfileKeys() throws Exception {
        Path path = tempDir.resolve("api-key.dat");
        FileSecretStore store = new FileSecretStore(path);
        store.saveApiKeys(new LinkedHashMap<>(Map.of(
                "openai", "key-one",
                "azure", "key-two")));

        assertEquals("key-one", store.loadApiKey("openai"));
        assertEquals("key-two", store.loadApiKey("azure"));
        store.deleteApiKey("azure");
        assertEquals("", store.loadApiKey("azure"));
    }

    @Test
    void legacyRawBase64KeyLoadsUnderMigrationId() throws Exception {
        Path path = tempDir.resolve("api-key.dat");
        Files.writeString(path, java.util.Base64.getEncoder().encodeToString(
                "legacy-key".getBytes(StandardCharsets.UTF_8)));

        FileSecretStore store = new FileSecretStore(path);
        assertEquals("legacy-key", store.loadApiKey("legacy-default"));
        assertFalse(store.loadApiKeys().containsKey("other"));
    }
}
