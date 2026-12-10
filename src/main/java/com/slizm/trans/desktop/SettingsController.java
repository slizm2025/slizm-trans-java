package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import com.slizm.trans.infrastructure.windows.WindowsDarkTitleBar;
import com.slizm.trans.model.ApiProfile;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.LanguageOption;
import com.slizm.trans.model.LanguageOptions;
import com.slizm.trans.model.PromptPreset;
import com.slizm.trans.model.PromptPresets;
import com.slizm.trans.model.TranslationSettings;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Accordion;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class SettingsController {
    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    /** 下拉框里代表"自定义"的哨兵项，模板正文以 promptArea 中的内容为准。 */
    private static final PromptPreset CUSTOM_SENTINEL = new PromptPreset(PromptPresets.CUSTOM_ID, "自定义", "");

    @FXML private ComboBox<ApiProfile> profileSelector;
    @FXML private Accordion profileAccordion;
    @FXML private Button deleteProfileButton;
    @FXML private TitledPane profilesSection;
    @FXML private TextField defaultModelField;
    @FXML private ComboBox<LanguageOption> targetLanguageBox;
    @FXML private ComboBox<LanguageOption> sourceLanguageBox;
    @FXML private ComboBox<PromptPreset> promptPresetBox;
    @FXML private TextArea promptArea;
    @FXML private CheckBox phoneticCheck;
    @FXML private CheckBox explanationCheck;
    @FXML private CheckBox examplesCheck;
    @FXML private CheckBox doubleAltCheck;
    @FXML private TextField hotkeyField;
    @FXML private Button recordHotkeyButton;
    @FXML private Button testButton;
    @FXML private Label hotkeyStatusLabel;
    @FXML private CheckBox clipboardFallbackCheck;
    @FXML private CheckBox selectionHttpCheck;
    @FXML private TextField selectionHttpPortField;
    @FXML private Label historyPathLabel;
    @FXML private Label statusLabel;

    private AppModel appModel;
    private final HotkeyRecorder hotkeyRecorder = new HotkeyRecorder();
    /** 记住用户最近的自定义模板：切去内置预设再切回来时不丢内容。 */
    private String lastCustomPrompt = "";
    /** 程序批量刷新提示词控件时置位，抑制联动监听互相触发。 */
    private boolean syncingPrompt;
    private boolean syncingProfiles;
    private final Map<String, ProfileEditor> profileEditors = new LinkedHashMap<>();
    private TranslationSettings loadedSettings;

    @FXML
    private void initialize() {
        configureLanguageBox(targetLanguageBox, LanguageOptions.targets());
        configureLanguageBox(sourceLanguageBox, LanguageOptions.sources());
        configurePromptControls();
        profileSelector.setCellFactory(list -> new ProfileCell());
        profileSelector.setButtonCell(new ProfileCell());
        profileSelector.valueProperty().addListener((obs, old, selected) -> {
            if (!syncingProfiles && selected != null) {
                expandProfile(selected.getId());
            }
        });

        hotkeyRecorder.setOnRecorded(hotkey -> Platform.runLater(() -> {
            hotkeyField.setText(hotkey);
            hotkeyStatusLabel.setText("已录制 " + hotkey);
            recordHotkeyButton.setText("录制");
        }));
    }

    private static void configureLanguageBox(ComboBox<LanguageOption> box, List<LanguageOption> catalog) {
        box.getItems().setAll(catalog);
        box.setCellFactory(list -> new LanguageCell());
        box.setButtonCell(new LanguageCell());
    }

    private void configurePromptControls() {
        promptPresetBox.getItems().setAll(PromptPresets.builtIns());
        promptPresetBox.getItems().add(CUSTOM_SENTINEL);
        promptPresetBox.setCellFactory(list -> new PromptPresetCell());
        promptPresetBox.setButtonCell(new PromptPresetCell());

        promptPresetBox.valueProperty().addListener((obs, old, preset) -> {
            if (syncingPrompt || preset == null) {
                return;
            }
            syncingPrompt = true;
            try {
                if (PromptPresets.CUSTOM_ID.equals(preset.id())) {
                    // 有历史自定义内容就恢复；没有则保留当前文本作为自定义的起点。
                    if (!lastCustomPrompt.isBlank()) {
                        promptArea.setText(lastCustomPrompt);
                    }
                } else {
                    promptArea.setText(preset.template());
                }
            } finally {
                syncingPrompt = false;
            }
        });

        // 在内置模板上动了任何字，就自动转为「自定义」，所见即所存。
        promptArea.textProperty().addListener((obs, old, text) -> {
            if (syncingPrompt) {
                return;
            }
            PromptPreset selected = promptPresetBox.getValue();
            String current = text == null ? "" : text;
            if (selected != null && PromptPresets.CUSTOM_ID.equals(selected.id())) {
                lastCustomPrompt = current;
                return;
            }
            if (selected != null && !current.equals(selected.template())) {
                lastCustomPrompt = current;
                syncingPrompt = true;
                try {
                    promptPresetBox.setValue(CUSTOM_SENTINEL);
                } finally {
                    syncingPrompt = false;
                }
            }
        });
    }

    public void setAppModel(AppModel appModel) {
        this.appModel = appModel;
        loadFromModel();
    }

    public void loadFromModel() {
        if (appModel == null) {
            return;
        }
        TranslationSettings settings = appModel.getSettings();
        loadedSettings = settings;
        renderProfiles(settings, appModel.getApiKeys());
        defaultModelField.setText(settings.getDefaultModelName());
        selectLanguage(targetLanguageBox, settings.getTargetLanguage(), LanguageOptions.targets());
        selectLanguage(sourceLanguageBox, settings.getSourceLanguage(), LanguageOptions.sources());
        loadPromptFrom(settings);
        phoneticCheck.setSelected(settings.isShowPhonetic());
        explanationCheck.setSelected(settings.isShowExplanation());
        examplesCheck.setSelected(settings.isShowExamples());
        applyHotkeyToView(settings.getHotkey());
        doubleAltCheck.setSelected(settings.isDoubleAltEnabled());
        clipboardFallbackCheck.setSelected(settings.isClipboardFallbackOnUiaMiss());
        selectionHttpCheck.setSelected(settings.isSelectionHttpEnabled());
        selectionHttpPortField.setText(String.valueOf(settings.getSelectionHttpPort()));
        historyPathLabel.setText(appModel.getHistoryDir().toString());
        statusLabel.setText("");
        hotkeyStatusLabel.setText("");
    }

    private void renderProfiles(TranslationSettings settings, Map<String, String> apiKeys) {
        Map<String, String> keys = apiKeys == null ? Map.of() : apiKeys;
        syncingProfiles = true;
        try {
            profileEditors.clear();
            profileAccordion.getPanes().clear();
            profileSelector.getItems().clear();
            List<ApiProfile> profiles = settings.getApiProfiles() == null
                    ? List.of() : settings.getApiProfiles();
            for (ApiProfile profile : profiles) {
                ProfileEditor editor = new ProfileEditor(profile, keys.getOrDefault(profile.getId(), ""),
                        profile.getId().equals(settings.getActiveApiProfileId()));
                profileEditors.put(profile.getId(), editor);
                profileAccordion.getPanes().add(editor.pane);
                profileSelector.getItems().add(profile);
            }
            // 配置组为空（手工改坏的 settings.json）时补一个默认组，避免下拉取 [0] 直接崩掉启动。
            if (profileSelector.getItems().isEmpty()) {
                ApiProfile fallback = new ApiProfile(ApiProfile.DEFAULT_ID, "默认配置",
                        "https://api.openai.com/v1", settings.getDefaultModelName() == null
                        ? "" : settings.getDefaultModelName());
                ProfileEditor editor = new ProfileEditor(fallback, "", true);
                profileEditors.put(fallback.getId(), editor);
                profileAccordion.getPanes().add(editor.pane);
                profileSelector.getItems().add(fallback);
            }
            ApiProfile active = findProfile(settings.getActiveApiProfileId());
            profileSelector.getSelectionModel().select(active == null
                    ? profileSelector.getItems().get(0) : active);
            deleteProfileButton.setDisable(profileSelector.getItems().size() <= 1);
        } finally {
            syncingProfiles = false;
        }
        refreshProfileHeaders();
        if (profileSelector.getValue() != null) {
            expandProfile(profileSelector.getValue().getId());
        }
    }

    private ApiProfile findProfile(String id) {
        if (id == null) {
            return null;
        }
        for (ApiProfile profile : profileSelector.getItems()) {
            if (id.equals(profile.getId())) {
                return profile;
            }
        }
        return null;
    }

    private void refreshProfileSelector() {
        String selectedId = profileSelector.getValue() == null
                ? null
                : profileSelector.getValue().getId();
        syncingProfiles = true;
        try {
            profileSelector.getItems().setAll(new ArrayList<>(profileSelector.getItems()));
            if (selectedId != null) {
                profileSelector.getSelectionModel().select(findProfile(selectedId));
            }
        } finally {
            syncingProfiles = false;
        }
    }

    /**
     * 只是展开某个配置组面板（用户想看/改内容），不改变哪个配置组是当前使用中的。
     *
     * <p>此前这里顺手改了下拉选择，而保存时活动配置取的是下拉选择的值——
     * 于是用户"展开看一眼旧配置"就把活动 API 配置切走了。看与选必须解耦。</p>
     */
    private void expandProfile(String id) {
        ProfileEditor editor = profileEditors.get(id);
        if (editor == null) {
            return;
        }
        syncingProfiles = true;
        try {
            ApiProfile current = profileSelector.getSelectionModel().getSelectedItem();
            if (current != null && !current.getId().equals(id)) {
                profileSelector.getSelectionModel().select(findProfile(id));
            }
            profileAccordion.setExpandedPane(editor.pane);
        } finally {
            syncingProfiles = false;
        }
    }

    /** 把某个配置组设为当前使用：更新单选、下拉显示与标题。活动配置的唯一来源。 */
    private void markActiveProfile(String id) {
        if (profileEditors.get(id) == null) {
            return;
        }
        syncingProfiles = true;
        try {
            profileSelector.getSelectionModel().select(findProfile(id));
            for (ApiProfile profile : profileSelector.getItems()) {
                ProfileEditor current = profileEditors.get(profile.getId());
                if (current != null) {
                    boolean selected = profile.getId().equals(id);
                    current.active.setSelected(selected);
                }
            }
        } finally {
            syncingProfiles = false;
        }
        refreshProfileHeaders();
        expandProfile(id);
    }

    /** 标题上的「当前使用」标记随活动配置刷新。 */
    private void refreshProfileHeaders() {
        for (ApiProfile profile : profileSelector.getItems()) {
            ProfileEditor current = profileEditors.get(profile.getId());
            if (current != null) {
                current.pane.setText(headerText(profile, current.active.isSelected()));
            }
        }
    }

    @FXML
    private void handleAddProfile() {
        String id = UUID.randomUUID().toString();
        ApiProfile profile = new ApiProfile(id, "新配置组", "https://api.openai.com/v1",
                defaultModelField.getText());
        profilesSection.setExpanded(true);
        // 新增组不得默认勾选「当前使用」：勾上会与既有活动组形成双勾选，
        // 且 activeProfileId() 按插入顺序取第一个勾选者，保存结果会与 UI 展示矛盾。
        ProfileEditor editor = new ProfileEditor(profile, "", false);
        profileEditors.put(id, editor);
        profileAccordion.getPanes().add(editor.pane);
        profileSelector.getItems().add(profile);
        // 新增只是展开编辑，不抢走「当前使用」——用户可能只是想备一个配置。
        expandProfile(id);
        deleteProfileButton.setDisable(false);
        statusLabel.setText("已新增配置组，请填写地址和 API Key 后保存");
    }

    @FXML
    private void handleDeleteProfile() {
        ApiProfile selected = profileSelector.getValue();
        if (selected == null) {
            return;
        }
        if (profileSelector.getItems().size() <= 1) {
            showError("无法删除", "至少需要保留一个 API 配置组");
            return;
        }
        boolean wasActive = selected.getId().equals(activeProfileId());
        profileEditors.remove(selected.getId());
        profileSelector.getItems().remove(selected);
        profileAccordion.getPanes().removeIf(pane -> selected.getId().equals(pane.getUserData()));
        ApiProfile replacement = profileSelector.getItems().get(0);
        // 删掉的是当前使用中的配置时，活动资格顺延给剩下的第一个，避免保存时没有活动配置。
        if (wasActive) {
            markActiveProfile(replacement.getId());
        } else {
            expandProfile(replacement.getId());
        }
        deleteProfileButton.setDisable(profileSelector.getItems().size() <= 1);
        statusLabel.setText("配置组已移除，点击「保存设置」后正式删除");
    }

    private void loadPromptFrom(TranslationSettings settings) {
        lastCustomPrompt = settings.getCustomPrompt() == null ? "" : settings.getCustomPrompt();
        syncingPrompt = true;
        try {
            if (PromptPresets.CUSTOM_ID.equalsIgnoreCase(settings.getPromptPreset())) {
                promptPresetBox.setValue(CUSTOM_SENTINEL);
                promptArea.setText(lastCustomPrompt);
            } else {
                PromptPreset preset = PromptPresets.findById(settings.getPromptPreset());
                promptPresetBox.setValue(preset);
                promptArea.setText(preset.template());
            }
        } finally {
            syncingPrompt = false;
        }
    }

    /** 配置里的代码若不在候选中（老版本手写的值），补进列表再选中，避免静默改掉用户的设置。 */
    private static void selectLanguage(ComboBox<LanguageOption> box, String code, List<LanguageOption> catalog) {
        LanguageOption option = LanguageOptions.resolve(code, catalog);
        if (!box.getItems().contains(option)) {
            box.getItems().add(option);
        }
        box.getSelectionModel().select(option);
    }

    @FXML
    private void handleResetPrompt() {
        // 自定义状态下恢复默认 = 回到「日常翻译」；内置状态下则重置当前预设的模板。
        PromptPreset selected = promptPresetBox.getValue();
        PromptPreset target = selected == null || PromptPresets.CUSTOM_ID.equals(selected.id())
                ? PromptPresets.GENERAL
                : PromptPresets.findById(selected.id());
        syncingPrompt = true;
        try {
            promptPresetBox.setValue(target);
            promptArea.setText(target.template());
        } finally {
            syncingPrompt = false;
        }
        statusLabel.setText("提示词已恢复为「" + target.displayName() + "」的默认模板");
    }

    @FXML
    private void handleRecordHotkey() {
        if (hotkeyRecorder.isRecording()) {
            hotkeyRecorder.stop();
            recordHotkeyButton.setText("录制");
            hotkeyStatusLabel.setText("已取消");
            return;
        }
        recordHotkeyButton.setText("取消");
        hotkeyStatusLabel.setText("按下修饰键 + 主键");
        hotkeyRecorder.start();
    }

    @FXML
    private void handleToggleDoubleAlt() {
        hotkeyStatusLabel.setText(doubleAltCheck.isSelected() ? "双击 Alt 与组合快捷键同时生效" : "");
    }

    private void applyHotkeyToView(String hotkey) {
        stopRecordingIfActive();
        hotkeyField.setText(hotkey == null || hotkey.isBlank()
                ? TranslationSettings.DEFAULT.getHotkey() : hotkey.trim());
        recordHotkeyButton.setDisable(false);
    }

    private void stopRecordingIfActive() {
        if (hotkeyRecorder.isRecording()) {
            hotkeyRecorder.stop();
            recordHotkeyButton.setText("录制");
            hotkeyStatusLabel.setText("");
        }
    }


    @FXML
    private void handleTestConnection() {
        try {
            TranslationSettings candidate = collectSettings();
            String apiKey = selectedApiKey(candidate.getActiveApiProfileId());
            testButton.setDisable(true);
            statusLabel.setText("正在测试连接...");
            appModel.testConnection(candidate, apiKey)
                    .whenComplete((message, error) -> Platform.runLater(() -> {
                        testButton.setDisable(false);
                        if (error != null) {
                            showError("连接失败", rootMessage(error));
                            statusLabel.setText("连接失败");
                        } else {
                            statusLabel.setText(message + "，点击「保存设置」应用语言与快捷键");
                        }
                    }));
        } catch (Exception e) {
            showError("参数有误", e.getMessage());
        }
    }

    @FXML
    private void handleSave() {
        try {
            TranslationSettings candidate = collectSettings();
            HotkeyConfiguration.parse(candidate.getHotkey());
            String hotkeyWarning = appModel.saveSettings(candidate, collectApiKeys());
            if (hotkeyWarning != null) {
                statusLabel.setText("设置已保存，但快捷键未生效");
                showWarning("快捷键未生效",
                        "配置与 API Key 已保存，但全局快捷键注册失败：\n" + hotkeyWarning
                                + "\n\n该组合可能已被其他程序占用，换一个再保存。");
            } else {
                statusLabel.setText("设置已保存");
            }
        } catch (Exception e) {
            log.warn("保存设置失败: {}", e.toString());
            showError("保存失败", e.getMessage());
            statusLabel.setText("保存失败");
        }
    }

    @FXML
    private void handleOpenHistory() {
        statusLabel.setText("正在打开翻译记录目录...");
        appModel.openHistoryFolder().whenComplete((ignored, error) -> Platform.runLater(() -> {
            if (error != null) {
                log.warn("打开翻译记录目录失败: {}", error.toString());
                statusLabel.setText("打开翻译记录目录失败");
                showError("打不开目录", rootMessage(error));
            } else {
                statusLabel.setText("已打开翻译记录目录");
            }
        }));
    }

    private TranslationSettings collectSettings() {
        TranslationSettings settings = new TranslationSettings();
        List<ApiProfile> profiles = new ArrayList<>();
        String activeId = activeProfileId();
        for (ProfileEditor editor : profileEditors.values()) {
            ApiProfile profile = editor.collectProfile();
            profile.validate();
            profiles.add(profile);
        }
        settings.setApiProfiles(profiles);
        settings.setActiveApiProfileId(activeId);
        settings.setDefaultModelName(defaultModelField.getText());
        settings.setTargetLanguage(selectedCode(targetLanguageBox));
        settings.setSourceLanguage(selectedCode(sourceLanguageBox));
        settings.setHotkey(hotkeyField.getText());
        settings.setDoubleAltEnabled(doubleAltCheck.isSelected());
        collectPromptInto(settings);
        settings.setShowPhonetic(phoneticCheck.isSelected());
        settings.setShowExplanation(explanationCheck.isSelected());
        settings.setShowExamples(examplesCheck.isSelected());
        settings.setClipboardFallbackOnUiaMiss(clipboardFallbackCheck.isSelected());
        settings.setSelectionHttpEnabled(selectionHttpCheck.isSelected());
        // 入口关闭时不解析端口框：清空/乱码的端口不该阻塞用户关闭这个功能。
        settings.setSelectionHttpPort(selectionHttpCheck.isSelected()
                ? parseSelectionHttpPort(selectionHttpPortField.getText())
                : loadedSettings == null ? 62107 : loadedSettings.getSelectionHttpPort());
        // 访问令牌不进 UI（高级配置，直接改 settings.json）：收集时从已加载设置回填，避免保存时被清空。
        if (loadedSettings != null) {
            settings.setSelectionHttpToken(loadedSettings.getSelectionHttpToken());
        }
        settings.validate();
        return settings;
    }

    private static int parseSelectionHttpPort(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("本地选词端口不能为空");
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("本地选词端口必须是数字: " + trimmed);
        }
    }

    private Map<String, String> collectApiKeys() {
        Map<String, String> apiKeys = new LinkedHashMap<>();
        for (ProfileEditor editor : profileEditors.values()) {
            String apiKey = editor.apiKeyField.getText() == null ? "" : editor.apiKeyField.getText().trim();
            if (apiKey.isBlank()
                    && !ApiProfile.LEGACY_ID.equals(editor.id)) {
                throw new IllegalArgumentException("API Key 不能为空: " + editor.nameField.getText());
            }
            apiKeys.put(editor.id, apiKey);
        }
        return apiKeys;
    }

    /**
     * 活动配置取「当前使用」单选框，而不是下拉选择——下拉只是浏览导航。
     * 没有勾选时退回下拉选择，仍没有就退回第一个配置组，保证必然有落点。
     */
    private String activeProfileId() {
        for (ProfileEditor editor : profileEditors.values()) {
            if (editor.active.isSelected()) {
                return editor.id;
            }
        }
        ApiProfile selected = profileSelector.getValue();
        if (selected != null) {
            return selected.getId();
        }
        return profileSelector.getItems().isEmpty() ? null : profileSelector.getItems().get(0).getId();
    }

    private String selectedApiKey(String profileId) {
        ProfileEditor editor = profileEditors.get(profileId);
        return editor == null || editor.apiKeyField.getText() == null ? "" : editor.apiKeyField.getText();
    }

    /**
     * 选中内置预设且文本未改动 → 存预设 id（自定义正文原样保留）；
     * 其余情况一律按自定义保存，所见即所存。
     */
    private void collectPromptInto(TranslationSettings settings) {
        PromptPreset selected = promptPresetBox.getValue();
        String text = promptArea.getText() == null ? "" : promptArea.getText().trim();
        if (selected != null && !PromptPresets.CUSTOM_ID.equals(selected.id())
                && text.equals(selected.template())) {
            settings.setPromptPreset(selected.id());
            settings.setCustomPrompt(lastCustomPrompt);
        } else {
            settings.setPromptPreset(PromptPresets.CUSTOM_ID);
            settings.setCustomPrompt(text);
            lastCustomPrompt = text;
        }
    }

    private static String selectedCode(ComboBox<LanguageOption> box) {
        LanguageOption selected = box.getSelectionModel().getSelectedItem();
        return selected == null ? "" : selected.code();
    }

    private void showError(String title, String message) {
        showAlert(Alert.AlertType.ERROR, title, message == null ? "未知错误" : message);
    }

    private void showWarning(String title, String message) {
        showAlert(Alert.AlertType.WARNING, title, message);
    }

    /** 弹窗与主界面同一套深色风格：挂载样式表、继承窗口图标、标题栏切深色。 */
    private void showAlert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.getDialogPane().getStylesheets()
                .add(SettingsController.class.getResource("/css/settings.css").toExternalForm());
        if (profileSelector.getScene() != null && profileSelector.getScene().getWindow() != null) {
            alert.initOwner(profileSelector.getScene().getWindow());
        }
        alert.setOnShown(e -> Platform.runLater(() -> WindowsDarkTitleBar.apply(title)));
        alert.showAndWait();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    /** 语言名用界面字体，语言代码用等宽字体：一眼区分人读的名字和机器读的值。 */
    private static final class LanguageCell extends ListCell<LanguageOption> {
        private final Label name = new Label();
        private final Label code = new Label();
        private final HBox row = new HBox(8, name, code);

        private LanguageCell() {
            row.setAlignment(Pos.CENTER_LEFT);
            code.getStyleClass().add("code-tag");
        }

        @Override
        protected void updateItem(LanguageOption item, boolean empty) {
            super.updateItem(item, empty);
            setText(null);
            if (empty || item == null) {
                setGraphic(null);
                return;
            }
            name.setText(item.label());
            code.setText(item.code());
            setGraphic(row);
        }
    }

    private static final class PromptPresetCell extends ListCell<PromptPreset> {
        @Override
        protected void updateItem(PromptPreset item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setText(empty || item == null ? null : item.displayName());
        }
    }

    private static final class ProfileCell extends ListCell<ApiProfile> {
        @Override
        protected void updateItem(ApiProfile item, boolean empty) {
            super.updateItem(item, empty);
            setText(empty || item == null ? null : item.getName());
        }
    }

    private final class ProfileEditor {
        private final String id;
        private TitledPane pane;
        private final TextField nameField = new TextField();
        private final TextField baseUrlField = new TextField();
        /**
         * 可编辑下拉：点「获取模型列表」拉取 provider 的可用模型后直接选择；
         * 也可以照旧手工输入（部分网关不提供 /models）。
         */
        private final ComboBox<String> modelBox = new ComboBox<>();
        private final Button fetchModelsButton = new Button("获取模型列表");
        private final PasswordField apiKeyField = new PasswordField();
        private final CheckBox active = new CheckBox("作为当前使用配置");

        private ProfileEditor(ApiProfile profile, String apiKey, boolean selected) {
            this.id = profile.getId();
            nameField.setText(profile.getName());
            baseUrlField.setText(profile.getBaseURL());
            modelBox.setEditable(true);
            modelBox.getEditor().setText(profile.getModelName());
            modelBox.getEditor().getStyleClass().add("mono");
            modelBox.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(modelBox, Priority.ALWAYS);
            fetchModelsButton.setOnAction(event -> handleFetchModels());
            apiKeyField.setText(apiKey == null ? "" : apiKey);
            nameField.getStyleClass().add("mono");
            baseUrlField.getStyleClass().add("mono");
            apiKeyField.getStyleClass().add("mono");
            active.setSelected(selected);
            // 勾选「当前使用」才是切换活动配置的唯一入口。
            active.setOnAction(event -> markActiveProfile(id));
            nameField.textProperty().addListener((obs, old, value) -> {
                ApiProfile item = findProfile(id);
                if (item != null) {
                    item.setName(value);
                    refreshProfileSelector();
                    refreshProfileHeaders();
                }
            });
            HBox modelRow = new HBox(8, modelBox, fetchModelsButton);
            modelRow.setAlignment(Pos.CENTER_LEFT);
            modelRow.setMaxWidth(Double.MAX_VALUE);
            VBox content = new VBox(7,
                    labeled("名称", nameField),
                    labeled("API 地址", baseUrlField),
                    labeled("模型", modelRow),
                    labeled("API Key", apiKeyField),
                    active);
            content.getStyleClass().add("profile-editor");
            pane = new TitledPane(headerText(profile, selected), content);
            pane.setUserData(id);
            pane.setAnimated(false);
            pane.expandedProperty().addListener((obs, wasExpanded, expanded) -> {
                if (expanded && !syncingProfiles) {
                    expandProfile(id);
                }
            });
        }

        /** 编辑中的模型名：以编辑器文本为准（下拉选中与手工输入都落在这里）。 */
        private String modelNameValue() {
            String value = modelBox.getEditor().getText();
            return value == null ? "" : value.trim();
        }

        private ApiProfile collectProfile() {
            return new ApiProfile(id, nameField.getText(), baseUrlField.getText(), modelNameValue());
        }

        /**
         * 用当前配置组填写的地址 + 密钥拉取模型列表。
         * 不要求先保存设置——「设置好 provider」即填好地址与密钥。
         */
        private void handleFetchModels() {
            String baseUrl = baseUrlField.getText() == null ? "" : baseUrlField.getText().trim();
            String apiKey = apiKeyField.getText() == null ? "" : apiKeyField.getText();
            if (baseUrl.isBlank()) {
                statusLabel.setText("请先填写 API 地址");
                return;
            }
            if (apiKey.isBlank()) {
                statusLabel.setText("请先填写 API Key");
                return;
            }
            fetchModelsButton.setDisable(true);
            statusLabel.setText("正在获取模型列表...");
            appModel.fetchAvailableModels(baseUrl, apiKey)
                    .whenComplete((models, error) -> Platform.runLater(() -> {
                        fetchModelsButton.setDisable(false);
                        if (error != null) {
                            statusLabel.setText("获取模型列表失败");
                            showError("获取模型失败", rootMessage(error));
                            return;
                        }
                        if (models == null || models.isEmpty()) {
                            statusLabel.setText("接口未返回任何模型，可手工输入模型名");
                            return;
                        }
                        String current = modelNameValue();
                        modelBox.getItems().setAll(models);
                        // 手工输入过的模型名不在列表里也保留可选，避免自定义名称被清掉。
                        if (!current.isBlank() && !models.contains(current)) {
                            modelBox.getItems().add(0, current);
                        }
                        if (current.isBlank()) {
                            modelBox.setValue(models.get(0));
                        } else if (models.contains(current)) {
                            modelBox.getSelectionModel().select(current);
                        }
                        statusLabel.setText("已获取 " + models.size() + " 个模型，点击模型框直接选择");
                    }));
        }

        private VBox labeled(String label, javafx.scene.Node field) {
            VBox box = new VBox(3, new Label(label), field);
            box.getStyleClass().add("profile-field");
            return box;
        }
    }

    private static String headerText(ApiProfile profile, boolean active) {
        return profile.getName() + (active ? "  · 当前使用" : "");
    }
}
