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
        if (!Files.exists(settingsPath)) {
            return TranslationSettings.defaults();
        }
        // 先读字节再解析：把「读取失败」和「内容损坏」分开处理。
        // 读取失败多是瞬时占用（杀软扫描、同步盘回传），文件本身没问题，
        // 绝不能搬走——否则用户配置会被静默重置。
        byte[] raw;
        try {
            raw = Files.readAllBytes(settingsPath);
        } catch (Exception e) {
            log.warn("读取设置文件失败（保留原文件，回退默认配置）: {}", e.getMessage());
            return TranslationSettings.defaults();
        }
        try {
            JsonNode root = mapper.readTree(raw);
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
            if (isDoubleAltHotkey(settings.getHotkey())) {
                settings.setHotkey(TranslationSettings.DEFAULT.getHotkey());
                if (!root.has("doubleAltEnabled")) {
                    settings.setDoubleAltEnabled(true);
                }
            }
            settings.validate();
            return settings;
        } catch (Exception e) {
            // 解析/语义校验失败：文件确实损坏，回退默认之前留一份，用户也许能手工救回。
            log.warn("设置文件损坏，回退默认配置: {}", e.getMessage());
            backupCorruptedFile();
            return TranslationSettings.defaults();
        }
    }

    private void backupCorruptedFile() {
        try {
            if (!Files.exists(settingsPath)) {
                return;
            }
            Path backup = settingsPath.resolveSibling(
                    "settings.corrupt-" + System.currentTimeMillis() + ".json");
            Files.move(settingsPath, backup, StandardCopyOption.REPLACE_EXISTING);
            log.warn("已把损坏的设置文件另存为 {}，下次启动将使用默认配置", backup);
        } catch (Exception e) {
            log.debug("备份损坏设置文件失败: {}", e.toString());
        }
    }

    public void save(TranslationSettings settings) throws Exception {
        settings.validate();
        AtomicFileWrites.write(settingsPath, temp -> mapper.writeValue(temp.toFile(), settings));
    }

    private static boolean isDoubleAltHotkey(String hotkey) {
        if (hotkey == null) {
            return false;
        }
        return "ALT+ALT".equalsIgnoreCase(hotkey.replace(" ", ""));
    }

    public Path getSettingsPath() {
        return settingsPath;
    }
}
