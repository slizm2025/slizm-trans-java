package com.slizm.trans.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiProfileTest {
    @Test
    void settingsRejectDuplicateNamesAndMissingActiveProfile() {
        TranslationSettings settings = TranslationSettings.defaults();
        ApiProfile first = settings.getApiProfiles().get(0);
        ApiProfile second = new ApiProfile("second", first.getName(), "https://example.com/v1");
        settings.setApiProfiles(List.of(first, second));
        assertThrows(IllegalArgumentException.class, settings::validate);

        second.setName("Other");
        settings.setActiveApiProfileId("missing");
        assertThrows(IllegalArgumentException.class, settings::validate);
    }

    @Test
    void deletingLastProfileIsRejected() {
        TranslationSettings settings = TranslationSettings.defaults();
        settings.setApiProfiles(List.of());
        assertThrows(IllegalArgumentException.class, settings::validate);
    }

    @Test
    void legacyProfileMigrationKeepsEndpoint() {
        TranslationSettings settings = new TranslationSettings(
                "https://legacy.example/v1", "model", "zh-Hans", "auto", "ALT+D");
        settings.migrateLegacyProfile();
        assertEquals(ApiProfile.LEGACY_ID, settings.getActiveApiProfileId());
        assertEquals("https://legacy.example/v1", settings.getBaseURL());
        assertEquals("model", settings.getModelName());
        assertEquals(ApiProfile.LEGACY_NAME, settings.getApiProfiles().get(0).getName());
    }

    @Test
    void activeProfilesKeepIndependentModels() {
        TranslationSettings settings = TranslationSettings.defaults();
        ApiProfile first = new ApiProfile("first", "First", "https://one.example/v1", "model-one");
        ApiProfile second = new ApiProfile("second", "Second", "https://two.example/v1", "model-two");
        settings.setApiProfiles(List.of(first, second));

        settings.setActiveApiProfileId("first");
        assertEquals("model-one", settings.getModelName());
        settings.setActiveApiProfileId("second");
        assertEquals("model-two", settings.getModelName());
    }

    @Test
    void oldGlobalModelMigratesToProfilesWithoutModelField() {
        TranslationSettings settings = TranslationSettings.defaults();
        ApiProfile profile = new ApiProfile();
        profile.setId("old-profile");
        profile.setName("Old profile");
        profile.setBaseURL("https://old.example/v1");
        settings.setApiProfiles(List.of(profile));
        settings.setModelName("legacy-model");
        settings.ensureApiProfiles();

        assertEquals("legacy-model", settings.getApiProfiles().get(0).getModelName());
    }
}
