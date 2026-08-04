package com.slizm.trans;

import com.slizm.trans.desktop.Panel;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.infrastructure.storage.SecretStore;
import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.storage.TranslationHistoryStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.ApiProfile;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationSettings;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

public class AppModel {
    private static final Logger log = LoggerFactory.getLogger(AppModel.class);
    /** 翻译记录保留天数，超期文件在启动时清理。 */
    private static final int HISTORY_RETENTION_DAYS = 30;

    private final SettingsStore settingsStore;
    private final SecretStore secretStore;
    private final UiaSelectionSidecarClient selectionClient;
    private final ConnectionTester connectionTester;
    private final GlobalHotkeyService hotkeyService;
    private final TranslationHistoryStore historyStore = new TranslationHistoryStore();
    private final TranslationController translationController;
    private final ExecutorService selectionExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "slizm-selection-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean selectionInFlight = new AtomicBoolean(false);

    private TranslationSettings settings;
    private String apiKey = "";
    /** 最近一次热键注册失败的原因，注册成功时为 null，用于保存设置后向 UI 反馈。 */
    private volatile String lastHotkeyError;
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
        this.settings.ensureApiProfiles();
        try {
            Map<String, String> storedKeys = secretStore.loadApiKeys();
            this.apiKey = resolveApiKey(storedKeys, this.settings);
            migrateLegacyApiKeyIfNeeded(storedKeys, this.settings);
        } catch (Exception e) {
            log.warn("加载 API Key 失败: {}", e.getMessage());
            this.apiKey = "";
        }
        this.translationController = new TranslationController(
                new TranslationService(settings, apiKey), historyStore);
        this.translationController.setLanguages(settings.getSourceLanguage(), settings.getTargetLanguage());
    }

    public void setSettingsVisibilityHandler(Consumer<Boolean> settingsVisibilityHandler) {
        this.settingsVisibilityHandler = settingsVisibilityHandler == null ? visible -> {
        } : settingsVisibilityHandler;
    }

    public void showSettings() {
        settingsVisibilityHandler.accept(true);
    }

    public void start() {
        historyStore.purgeOlderThan(HISTORY_RETENTION_DAYS);
        rebindHotkey();
    }

    public TranslationSettings getSettings() {
        return settings.copy();
    }

    public String getApiKey() {
        return apiKey;
    }

    public Map<String, String> getApiKeys() {
        try {
            return new LinkedHashMap<>(secretStore.loadApiKeys());
        } catch (Exception e) {
            log.warn("加载 API Key 配置失败: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 保存设置并重建服务、重绑热键。
     * 返回 null 表示完全成功；返回非 null 表示配置已保存但全局热键未生效，内容为可展示给用户的原因。
     */
    public String saveSettings(TranslationSettings newSettings, String newApiKey) throws Exception {
        newSettings.ensureApiProfiles();
        String activeId = newSettings.getActiveApiProfileId();
        Map<String, String> keys = getApiKeys();
        keys.put(activeId, newApiKey == null ? "" : newApiKey);
        return saveSettings(newSettings, keys);
    }

    public String saveSettings(TranslationSettings newSettings, Map<String, String> newApiKeys) throws Exception {
        newSettings.ensureApiProfiles();
        newSettings.validate();
        HotkeyConfiguration.parse(newSettings.getHotkey());

        Map<String, String> previousKeys;
        try {
            previousKeys = new LinkedHashMap<>(secretStore.loadApiKeys());
        } catch (Exception e) {
            throw new IllegalStateException("加载现有 API Key 失败，未保存设置", e);
        }

        Map<String, String> normalizedKeys = new LinkedHashMap<>();
        for (var profile : newSettings.getApiProfiles()) {
            String key = newApiKeys == null ? null : newApiKeys.get(profile.getId());
            if ((key == null || key.isBlank())
                    && !ApiProfile.LEGACY_ID.equals(profile.getId())) {
                throw new IllegalArgumentException("API Key 不能为空: " + profile.getName());
            }
            normalizedKeys.put(profile.getId(), key == null ? "" : key.trim());
        }

        String activeId = newSettings.getActiveApiProfileId();
        String activeKey = normalizedKeys.getOrDefault(activeId, "");
        TranslationSettings previousSettings = this.settings;
        String previousApiKey = this.apiKey;
        try {
            // 先提交凭据；元数据保存失败时恢复旧凭据，避免删除配置后遗留可用密钥。
            secretStore.saveApiKeys(normalizedKeys);
            try {
                settingsStore.save(newSettings);
            } catch (Exception settingsError) {
                try {
                    secretStore.saveApiKeys(previousKeys);
                } catch (Exception restoreError) {
                    settingsError.addSuppressed(restoreError);
                }
                throw settingsError;
            }
        } catch (Exception e) {
            this.settings = previousSettings;
            this.apiKey = previousApiKey;
            throw e;
        }
        this.settings = newSettings.copy();
        this.apiKey = activeKey;
        translationController.setService(new TranslationService(this.settings, this.apiKey));
        translationController.setLanguages(this.settings.getSourceLanguage(), this.settings.getTargetLanguage());
        boolean hotkeyOk = rebindHotkey();
        log.info("设置已保存: model={}, hotkey={}, hotkeyRegistered={}",
                settings.getModelName(), settings.getHotkey(), hotkeyOk);
        if (!hotkeyOk && SecretStores.isWindows()) {
            return lastHotkeyError == null ? "全局热键注册失败" : lastHotkeyError;
        }
        return null;
    }

    public void translateSelection() {
        submitSelectionRead(selectionClient.captureSourceWindow());
    }

    /** 供托盘菜单在抢走焦点之前记录来源窗口。 */
    public long captureForegroundWindow() {
        return selectionClient.captureSourceWindow();
    }

    public void translateSelection(long sourceHwnd) {
        submitSelectionRead(sourceHwnd);
    }

    private void submitSelectionRead(long sourceHwnd) {
        if (!selectionInFlight.compareAndSet(false, true)) {
            log.debug("已有选区读取正在进行，忽略重复触发");
            return;
        }

        try {
            selectionExecutor.execute(() -> {
                try {
                    SelectionResult selection = sourceHwnd == 0L
                            ? selectionClient.getSelectedText()
                            : selectionClient.getSelectedText(sourceHwnd);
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
                } catch (Exception e) {
                    log.warn("读取选区失败: {}", e.toString());
                    showPanel("", "读取选区失败: " + e.getMessage());
                } finally {
                    selectionInFlight.set(false);
                }
            });
        } catch (RuntimeException e) {
            selectionInFlight.set(false);
            log.warn("提交选区读取任务失败: {}", e.toString());
            showPanel("", "读取选区失败: " + e.getMessage());
        }
    }

    /**
     * 悬浮面板上的语言快捷切换：只改语言并立即持久化，其余配置原样保留；
     * retranslateText 非空时用新语言直接重译，用户切完马上看到新结果。
     */
    public void applyQuickLanguages(String sourceLanguage, String targetLanguage, String retranslateText) {
        try {
            TranslationSettings updated = settings.copy();
            updated.setSourceLanguage(sourceLanguage);
            updated.setTargetLanguage(targetLanguage);
            updated.validate();
            settingsStore.save(updated);
            this.settings = updated;
            translationController.setService(new TranslationService(this.settings, this.apiKey));
            translationController.setLanguages(sourceLanguage, targetLanguage);
            log.info("语言已快捷切换: {} -> {}", sourceLanguage, targetLanguage);
            if (retranslateText != null && !retranslateText.isBlank()) {
                translationController.translate(retranslateText);
            }
        } catch (Exception e) {
            log.warn("快捷切换语言失败: {}", e.toString());
            showPanel("", "切换语言失败: " + e.getMessage());
        }
    }

    public CompletableFuture<String> testConnection(TranslationSettings candidate, String candidateApiKey) {
        return connectionTester.test(candidate, candidateApiKey);
    }

    public Path getHistoryDir() {
        return historyStore.getHistoryDir();
    }

    /**
     * 在系统文件管理器中打开翻译记录目录。
     * {@code Desktop.open} 会阻塞到资源管理器响应，因此放到后台线程，避免卡住 UI。
     */
    public CompletableFuture<Void> openHistoryFolder() {
        return CompletableFuture.runAsync(() -> {
            Path dir = historyStore.getHistoryDir();
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new CompletionException(new IOException("无法创建翻译记录目录: " + dir, e));
            }
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    Desktop.getDesktop().open(dir.toFile());
                    return;
                }
            } catch (Exception e) {
                log.debug("Desktop.open 打开记录目录失败，改用 explorer: {}", e.toString());
            }
            try {
                // explorer 打开目录成功时也可能返回非 0，因此不检查退出码。
                new ProcessBuilder("explorer.exe", dir.toString()).start();
            } catch (IOException e) {
                throw new CompletionException(new IOException("无法打开翻译记录目录: " + dir, e));
            }
        });
    }

    public boolean rebindHotkey() {
        try {
            HotkeyConfiguration configuration = HotkeyConfiguration.parse(settings.getHotkey());
            boolean registered = hotkeyService.register(configuration, sourceHwnd -> translateSelection(sourceHwnd));
            if (!registered && !SecretStores.isWindows()) {
                log.info("非 Windows 平台跳过全局热键，当前快捷键配置: {}", configuration.getDisplay());
            }
            lastHotkeyError = registered ? null : "热键注册失败: " + configuration.getDisplay();
            return registered;
        } catch (Exception e) {
            lastHotkeyError = e.getMessage();
            log.warn("注册全局热键失败: {}", e.getMessage());
            return false;
        }
    }

    public void shutdown() {
        translationController.cancelCurrentRequest();
        hotkeyService.unregister();
        selectionExecutor.shutdownNow();
        historyStore.shutdown();
    }

    private void showPanel(String original, String translated) {
        if (Platform.isFxApplicationThread()) {
            Panel.show(original, translated);
        } else {
            Platform.runLater(() -> Panel.show(original, translated));
        }
    }

    private static String resolveApiKey(Map<String, String> storedKeys, TranslationSettings settings) {
        if (storedKeys == null) {
            return "";
        }
        String activeId = settings.getActiveApiProfileId();
        String active = storedKeys.get(activeId);
        if (active != null) {
            return active;
        }
        String legacy = storedKeys.get(ApiProfile.LEGACY_ID);
        if (legacy != null) {
            return legacy;
        }
        String defaultKey = storedKeys.get(ApiProfile.DEFAULT_ID);
        return defaultKey == null ? "" : defaultKey;
    }

    private void migrateLegacyApiKeyIfNeeded(Map<String, String> storedKeys, TranslationSettings loadedSettings) {
        if (storedKeys == null || storedKeys.containsKey(loadedSettings.getActiveApiProfileId())) {
            return;
        }
        String legacy = storedKeys.get(ApiProfile.LEGACY_ID);
        if (legacy == null) {
            legacy = storedKeys.get(ApiProfile.DEFAULT_ID);
        }
        if (legacy == null) {
            return;
        }
        Map<String, String> migrated = new LinkedHashMap<>(storedKeys);
        migrated.put(loadedSettings.getActiveApiProfileId(), legacy);
        try {
            secretStore.saveApiKeys(migrated);
        } catch (Exception e) {
            log.debug("迁移旧 API Key 到当前配置组失败: {}", e.toString());
        }
    }
}