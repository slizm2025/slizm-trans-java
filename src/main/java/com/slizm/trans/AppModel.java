package com.slizm.trans;

import com.slizm.trans.infrastructure.http.SelectionHttpServer;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.llm.TranslationService;
import com.slizm.trans.infrastructure.storage.SecretStore;
import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.storage.TranslationHistoryStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.SelectionStrategyMemory;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.ApiProfile;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.TranslationSettings;
import com.slizm.trans.translation.PanelTranslationView;
import com.slizm.trans.translation.PetStatusReporter;
import com.slizm.trans.translation.StrategySelectionReader;
import com.slizm.trans.translation.TranslationFlow;
import com.slizm.trans.translation.TranslationHistoryRecorder;
import com.slizm.trans.translation.TranslationServiceEngine;
import com.slizm.trans.translation.UiaSelectionReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
    private final TranslationFlow translationFlow;
    /** 按窗口类学习的取词策略记忆（独立小文件持久化，见 SelectionStrategyMemory）。 */
    private final SelectionStrategyMemory selectionStrategyMemory =
            new SelectionStrategyMemory(SelectionStrategyMemory.defaultStoragePath());
    /** 本地 HTTP 选词入口（SnipDo 等外部划词工具提交文本）；未启用时为 null。 */
    private volatile SelectionHttpServer selectionHttpServer;

    /**
     * 全应用共享的 HTTP 客户端：连接池跨"保存设置/快切语言"复用。
     * 之前每次改配置都 new TranslationService → new HttpClient，
     * DNS+TCP+TLS 全部重付，热连接全部作废。
     */
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    /** 最近一次连接预热的在途请求，退出时先取消再关闭 HttpClient，避免 close 阻塞 FX 线程。 */
    private volatile CompletableFuture<HttpResponse<Void>> warmUpFuture;
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
                // null 表示由最终构造器用共享 HttpClient 创建（this(...) 委托参数
                // 里不能引用尚未初始化的字段，只能在构造器体内补建）。
                null,
                new GlobalHotkeyService());
    }

    public AppModel(SettingsStore settingsStore,
                    SecretStore secretStore,
                    UiaSelectionSidecarClient selectionClient,
                    ConnectionTester connectionTester,
                    GlobalHotkeyService hotkeyService) {
        this(settingsStore, secretStore, selectionClient, connectionTester, hotkeyService, null);
    }

    AppModel(SettingsStore settingsStore,
             SecretStore secretStore,
             UiaSelectionSidecarClient selectionClient,
             ConnectionTester connectionTester,
             GlobalHotkeyService hotkeyService,
             TranslationFlow translationFlowOverride) {
        this.settingsStore = settingsStore;
        this.secretStore = secretStore;
        this.selectionClient = selectionClient;
        // 连接测试复用共享 HttpClient：独立实例意味着独立连接池，
        // 测一次连接就多付一次 DNS+TCP+TLS，热连接也不共享。
        this.connectionTester = connectionTester != null ? connectionTester : new ConnectionTester(httpClient);
        this.hotkeyService = hotkeyService;
        this.settings = settingsStore.load();
        this.settings.ensureApiProfiles();
        try {
            this.apiKey = secretStore.loadApiKey(this.settings.getActiveApiProfileId());
        } catch (Exception e) {
            log.warn("加载 API Key 失败: {}", e.getMessage());
            this.apiKey = "";
        }
        this.translationFlow = translationFlowOverride == null
                ? new TranslationFlow(
                        new StrategySelectionReader(
                                new UiaSelectionReader(selectionClient),
                                selectionStrategyMemory,
                                () -> settings.isClipboardFallbackOnUiaMiss()),
                        new TranslationServiceEngine(new TranslationService(settings, apiKey, httpClient, MAPPER)),
                        new PanelTranslationView(),
                        new PetStatusReporter(),
                        new TranslationHistoryRecorder(historyStore),
                        Executors.newSingleThreadExecutor(runnable -> {
                            Thread thread = new Thread(runnable, "slizm-selection-worker");
                            thread.setDaemon(true);
                            return thread;
                        }))
                : translationFlowOverride;
        this.translationFlow.setLanguages(settings.getSourceLanguage(), settings.getTargetLanguage());
        this.translationFlow.setCacheFingerprint(cacheFingerprint(this.settings, this.apiKey));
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
        // 启动即预热侧车守护进程：把 ~1.2s 的 .NET 进程启动成本挪到应用启动阶段，
        // 用户第一次划词时守护进程已就绪，省去当场等待。
        selectionClient.warmUp();
        warmUpHttpConnection();
        startSelectionHttpServer();
    }

    /**
     * 启动本地 HTTP 选词入口（SnipDo 等外部划词工具 POST 文本进来）。
     * 纯 best-effort：端口被占或配置非法只记日志，不影响主流程。
     */
    private void startSelectionHttpServer() {
        stopSelectionHttpServer();
        if (!settings.isSelectionHttpEnabled()) {
            return;
        }
        try {
            selectionHttpServer = SelectionHttpServer.start(
                    settings.getSelectionHttpPort(),
                    text -> translationFlow.translateText(text),
                    () -> settings.getSelectionHttpToken());
            log.info("本地选词入口已启动: http://127.0.0.1:{}/selection", settings.getSelectionHttpPort());
        } catch (Throwable t) {
            // 捕 Throwable 而非 Exception：运行时镜像若缺 jdk.httpserver 模块，
            // 这里抛的是 NoClassDefFoundError。HTTP 入口是可选增强，
            // 打包配置失误时降级为"没有本地选词入口"，绝不能拖垮应用启动。
            log.warn("本地选词入口启动失败（端口 {}）: {}",
                    settings.getSelectionHttpPort(), t.toString());
        }
    }

    private void stopSelectionHttpServer() {
        SelectionHttpServer server = selectionHttpServer;
        selectionHttpServer = null;
        if (server != null) {
            try {
                server.close();
            } catch (Exception e) {
                log.debug("停止本地选词入口失败: {}", e.toString());
            }
        }
    }

    /**
     * 对 API 网关根路径发一个免费 GET：提前完成 DNS+TCP+TLS 握手，
     * keep-alive 窗口内的首次划词直接复用热连接。纯 best-effort，
     * 离线/网关拒绝都只记 debug 日志，不影响任何功能。
     */
    private void warmUpHttpConnection() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(settings.normalizedBaseUrl()))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            // 登记 future：退出时要主动取消，否则 httpClient.close() 会等这个
            // 在途请求结束（最长 10s 超时），用户会看到退出时 UI 冻结。
            warmUpFuture = httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            warmUpFuture.whenComplete((ignored, error) -> {
                if (error != null) {
                    log.debug("HTTP 连接预热失败（不影响使用）: {}", error.toString());
                }
            });
        } catch (Exception e) {
            log.debug("HTTP 连接预热跳过: {}", e.toString());
        }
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
        translationFlow.configure(new TranslationServiceEngine(
                        new TranslationService(this.settings, this.apiKey, httpClient, MAPPER)),
                this.settings.getSourceLanguage(), this.settings.getTargetLanguage(),
                cacheFingerprint(this.settings, this.apiKey));
        boolean hotkeyOk = rebindHotkey();
        // 选词入口可能改了端口/开关：按新设置重启。
        startSelectionHttpServer();
        log.info("设置已保存: model={}, hotkey={}, hotkeyRegistered={}",
                settings.getModelName(), settings.getHotkey(), hotkeyOk);
        if (!hotkeyOk && SecretStores.isWindows()) {
            return lastHotkeyError == null ? "全局热键注册失败" : lastHotkeyError;
        }
        return null;
    }

    public void translateSelection() {
        translationFlow.translateSelection();
    }

    /** 供托盘菜单在抢走焦点之前记录来源窗口。 */
    public long captureForegroundWindow() {
        return translationFlow.captureSourceWindow();
    }

    public void translateSelection(long sourceHwnd) {
        translationFlow.translateSelection(sourceHwnd);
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
            translationFlow.configure(new TranslationServiceEngine(
                            new TranslationService(this.settings, this.apiKey, httpClient, MAPPER)),
                    sourceLanguage, targetLanguage, cacheFingerprint(this.settings, this.apiKey));
            log.info("语言已快捷切换: {} -> {}", sourceLanguage, targetLanguage);
            if (retranslateText != null && !retranslateText.isBlank()) {
                translationFlow.translateText(retranslateText);
            }
        } catch (Exception e) {
            log.warn("快捷切换语言失败: {}", e.toString());
            translationFlow.showMessage("", "切换语言失败: " + e.getMessage());
        }
    }

    /** 托盘「清空译文缓存」：缓存只在同配置同原文时命中，清掉只影响下次是否走网络。 */
    public void clearTranslationCache() {
        translationFlow.clearCache();
        log.info("译文缓存已手动清空");
    }

    /**
     * 译文缓存指纹：所有会影响译文输出的配置都进键，改一项即整体失效。
     * 语言由 {@code TranslationFlow} 自己拼在后面，这里只管端点/模型/预设/提示词/输出选项/密钥。
     *
     * <p>组件用「长度前缀」拼接而非裸 {@code |} 分隔：用户可控的 baseUrl/modelName
     * 里若含 {@code |}，裸拼接会让不同组合撞出同一指纹（a|b+c 与 a+b|c），
     * 缓存返回错误配置下的译文。</p>
     */
    private static String cacheFingerprint(TranslationSettings settings, String apiKey) {
        return segment(settings.normalizedBaseUrl())
                + segment(settings.getModelName())
                + segment(settings.getPromptPreset())
                + digest(settings.getCustomPrompt())
                + (settings.isShowPhonetic() ? '1' : '0')
                + (settings.isShowExplanation() ? '1' : '0')
                + (settings.isShowExamples() ? '1' : '0')
                + digest(apiKey);
    }

    /** 长度前缀段：先声明内容长度再放内容，内容含分隔符也不会产生歧义。 */
    private static String segment(String value) {
        int length = value == null ? 0 : value.length();
        return length + ":" + (value == null ? "" : value) + '|';
    }

    /** 取摘要而不是原文：指纹只用于失效判断，没必要让密钥原文再多留一份在缓存键里。 */
    private static String digest(String value) {
        if (value == null || value.isEmpty()) {
            return "-";
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    public CompletableFuture<String> testConnection(TranslationSettings candidate, String candidateApiKey) {
        return connectionTester.test(candidate, candidateApiKey);
    }

    /**
     * 拉取指定 provider（地址 + 密钥）的可用模型列表，供设置页直接下拉选择。
     * 复用共享 HttpClient；地址和密钥来自编辑中的配置组字段，无需先保存。
     */
    public CompletableFuture<java.util.List<String>> fetchAvailableModels(String baseUrl, String apiKey) {
        return connectionTester.fetchModels(baseUrl, apiKey);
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
            boolean registered = hotkeyService.register(configuration, settings.isDoubleAltEnabled(),
                    sourceHwnd -> translateSelection(sourceHwnd));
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

    /**
     * 退出清理链：每一项独立容错。
     * 之前任何一环抛异常都会让后续环节（托盘、热钩子、侧车进程）全部漏释放，
     * 留下孤儿进程或残留托盘图标。
     */
    public void shutdown() {
        runShutdownStep("关闭翻译流程", translationFlow::close);
        runShutdownStep("注销全局热键", hotkeyService::unregister);
        runShutdownStep("关闭历史记录", historyStore::shutdown);
        runShutdownStep("停止本地选词入口", this::stopSelectionHttpServer);
        runShutdownStep("关闭选区侧车", () -> {
            try {
                selectionClient.close();
            } catch (Exception e) {
                log.debug("关闭选区侧车失败: {}", e.toString());
            }
        });
        runShutdownStep("取消连接预热", () -> {
            CompletableFuture<HttpResponse<Void>> future = warmUpFuture;
            if (future != null) {
                future.cancel(true);
            }
        });
        runShutdownStep("关闭共享 HTTP 客户端", httpClient::close);
    }

    private void runShutdownStep(String description, Runnable step) {
        try {
            step.run();
        } catch (Exception e) {
            log.warn("{}失败: {}", description, e.toString());
        }
    }

}
