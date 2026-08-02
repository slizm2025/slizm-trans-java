package com.slizm.trans.model;

import com.slizm.trans.infrastructure.storage.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationSettingsStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void roundTripSettings() throws Exception {
        Path file = tempDir.resolve("settings.json");
        SettingsStore store = new SettingsStore(file);

        TranslationSettings settings = TranslationSettings.defaults();
        settings.setModelName("gpt-test");
        settings.setHotkey("CTRL+ALT+T");
        store.save(settings);

        TranslationSettings loaded = store.load();
        assertEquals("gpt-test", loaded.getModelName());
        assertEquals("CTRL+ALT+T", loaded.getHotkey());
        assertTrue(Files.exists(file));
    }

    @Test
    void damagedFileFallsBackToDefault() throws Exception {
        Path file = tempDir.resolve("settings.json");
        Files.writeString(file, "{not-json");
        SettingsStore store = new SettingsStore(file);
        TranslationSettings loaded = store.load();
        assertEquals(TranslationSettings.DEFAULT.getModelName(), loaded.getModelName());
    }
}