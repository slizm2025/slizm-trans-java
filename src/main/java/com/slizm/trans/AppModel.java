package com.slizm.trans;

import com.slizm.trans.desktop.Panel;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.infrastructure.storage.SecretStore;
import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationSettings;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public class AppModel {
    private static final Logger log = LoggerFactory.getLogger(AppModel.class);

    private final SettingsStore settingsStore;
    private final SecretStore secretStore;
    private final UiaSelectionSidecarClient selectionClient;
    private final ConnectionTester connectionTester;
    private final GlobalHotkeyService hotkeyService;
    private final TranslationController translationController;

    private TranslationSettings settings;
    private String apiKey = "";
    private Consumer<Boolean> settingsVisibilityHandler = visible -> {
    };

    public AppModel() {
        this(new SettingsStore(SettingsStore.defaultSettingsPath()),
                SecretStores.createDefault(),
                new UiaSelectionSidecarClient(),
                new ConnectionTester(),
                new GlobalHotkeyService());
    }

    public AppModel(SettingsStore settingsStore,
                    SecretStore secretStore,
                    UiaSelectionSidecarClient selectionClient,
                    ConnectionTester connectionTester,
                    GlobalHotkeyService hotkeyService) {
        this.settingsStore = settingsStore;
        this.secretStore = secretStore;
        this.selectionClient = selectionClient;
        this.connectionTester = connectionTester;
        this.hotkeyService = hotkeyService;
        this.settings = settingsStore.load();
        try {
            this.apiKey = secretStore.loadApiKey();
        } catch (Exception e) {
            log.warn("加载 API Key 失败: {}", e.getMessage());
            this.apiKey = "";
        }
        this.translationController = new TranslationController(new TranslationService(settings, apiKey));
    }

    public void setSettingsVisibilityHandler(Consumer<Boolean> settingsVisibilityHandler) {
        this.settingsVisibilityHandler = settingsVisibilityHandler == null ? visible -> {
        } : settingsVisibilityHandler;
    }

    public void showSettings() {
        settingsVisibilityHandler.accept(true);
    }

    public void start() {
        rebindHotkey();
    }

    public TranslationSettings getSettings() {
        return settings.copy();
    }

    public String getApiKey() {
        return apiKey;
    }

    public void saveSettings(TranslationSettings newSettings, String newApiKey) throws Exception {
        newSettings.validate();
        HotkeyConfiguration.parse(newSettings.getHotkey());
        settingsStore.save(newSettings);
        secretStore.saveApiKey(newApiKey == null ? "" : newApiKey);
        this.settings = newSettings.copy();
        this.apiKey = newApiKey == null ? "" : newApiKey;
        translationController.setService(new TranslationService(this.settings, this.apiKey));
        rebindHotkey();
        log.info("设置已保存: model={}, hotkey={}", settings.getModelName(), settings.getHotkey());
    }

    public void translateSelection() {
        SelectionResult selection = selectionClient.getSelectedText();
        if (!selection.isSuccess() || !selection.hasText()) {
            String message = selection.getError() == null ? "未检测到选中文本" : selection.getError();
            showPanel("", message);
            return;
        }
        String text = selection.getText();
        if (selection.isTruncated()) {
            log.info("选区文本已截断，长度={}", text.length());
        }
        translationController.translate(text);
    }

    public CompletableFuture<String> testConnection(TranslationSettings candidate, String candidateApiKey) {
        return connectionTester.test(candidate, candidateApiKey);
    }

    public void rebindHotkey() {
        try {
            HotkeyConfiguration configuration = HotkeyConfiguration.parse(settings.getHotkey());
            boolean registered = hotkeyService.register(configuration, this::translateSelection);
            if (!registered && !SecretStores.isWindows()) {
                log.info("非 Windows 平台跳过全局热键，当前快捷键配置: {}", configuration.getDisplay());
            }
        } catch (Exception e) {
            log.warn("注册全局热键失败: {}", e.getMessage());
        }
    }

    public void shutdown() {
        translationController.cancelCurrentRequest();
        hotkeyService.unregister();
    }

    private void showPanel(String original, String translated) {
        if (Platform.isFxApplicationThread()) {
            Panel.show(original, translated);
        } else {
            Platform.runLater(() -> Panel.show(original, translated));
        }
    }
}