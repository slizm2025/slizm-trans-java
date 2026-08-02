package com.slizm.trans.model;

import com.slizm.trans.infrastructure.storage.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @Test
    void roundTripPromptAndOutputSettings() throws Exception {
        Path file = tempDir.resolve("settings.json");
        SettingsStore store = new SettingsStore(file);

        TranslationSettings settings = TranslationSettings.defaults();
        settings.setPromptPreset("custom");
        settings.setCustomPrompt("My template into {target}");
        settings.setShowPhonetic(true);
        settings.setShowExamples(true);
        store.save(settings);

        TranslationSettings loaded = store.load();
        assertEquals("custom", loaded.getPromptPreset());
        assertEquals("My template into {target}", loaded.getCustomPrompt());
        assertTrue(loaded.isShowPhonetic());
        assertFalse(loaded.isShowExplanation());
        assertTrue(loaded.isShowExamples());
    }

    /** 老版本配置文件没有提示词/输出字段：加载后应得到安全的默认值，而不是空指针或非法状态。 */
    @Test
    void legacySettingsFileGetsPromptDefaults() throws Exception {
        Path file = tempDir.resolve("settings.json");
        Files.writeString(file, """
                {
                  "baseURL": "https://api.openai.com/v1",
                  "modelName": "gpt-4o-mini",
                  "targetLanguage": "zh-Hans",
                  "sourceLanguage": "auto",
                  "hotkey": "ALT+D"
                }
                """);
        SettingsStore store = new SettingsStore(file);

        TranslationSettings loaded = store.load();
        assertEquals("general", loaded.getPromptPreset());
        assertEquals("", loaded.getCustomPrompt());
        assertFalse(loaded.isShowPhonetic());
        assertFalse(loaded.isShowExplanation());
        assertFalse(loaded.isShowExamples());
        loaded.validate();
    }

    /** 声明为自定义但正文为空属于非法状态，加载时应回退默认配置。 */
    @Test
    void blankCustomPromptFailsValidation() {
        TranslationSettings settings = TranslationSettings.defaults();
        settings.setPromptPreset("custom");
        settings.setCustomPrompt("  ");
        assertThrows(IllegalArgumentException.class, settings::validate);
    }
}