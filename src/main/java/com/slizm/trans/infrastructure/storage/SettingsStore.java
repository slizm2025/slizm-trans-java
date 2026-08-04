package com.slizm.trans.infrastructure.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.slizm.trans.model.TranslationSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

public class SettingsStore {
    private static final Logger log = LoggerFactory.getLogger(SettingsStore.class);

    private final Path settingsPath;
    private final ObjectMapper mapper;

    public SettingsStore(Path settingsPath) {
        this.settingsPath = settingsPath;
        this.mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    }

    public static Path defaultSettingsPath() {
        return Path.of(System.getProperty("user.home"), ".slizmtrans", "settings.json");
    }

    public static Path defaultSecretPath() {
        return Path.of(System.getProperty("user.home"), ".slizmtrans", "api-key.dat");
    }

    public TranslationSettings load() {
        try {
            if (!Files.exists(settingsPath)) {
                return TranslationSettings.defaults();
            }
            JsonNode root = mapper.readTree(settingsPath.toFile());
            TranslationSettings settings = mapper.treeToValue(root, TranslationSettings.class);
            if (settings == null) {
                return TranslationSettings.defaults();
            }
            if (!root.has("apiProfiles")) {
                settings.migrateLegacyProfile();
            } else {
                settings.ensureApiProfiles();
            }
            if (!root.has("defaultModelName")) {
                settings.setDefaultModelName(settings.getModelName());
            }
            settings.validate();
            return settings;
        } catch (Exception e) {
            log.warn("加载设置失败，回退默认配置: {}", e.getMessage());
            return TranslationSettings.defaults();
        }
    }

    public void save(TranslationSettings settings) throws Exception {
        settings.validate();
        Files.createDirectories(settingsPath.getParent());
        Path temp = settingsPath.resolveSibling(settingsPath.getFileName() + ".tmp");
        mapper.writeValue(temp.toFile(), settings);
        Files.move(temp, settingsPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public Path getSettingsPath() {
        return settingsPath;
    }
}
