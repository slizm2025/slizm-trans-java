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
    @FXML private TextField hotkeyField;
    @FXML private Button recordHotkeyButton;
    @FXML private Button testButton;
    @FXML private Label hotkeyStatusLabel;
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
        hotkeyField.setText(settings.getHotkey());
        historyPathLabel.setText(appModel.getHistoryDir().toString());
        statusLabel.setText("");
        hotkeyStatusLabel.setText("");
    }

    private void renderProfiles(TranslationSettings settings, Map<String, String> apiKeys) {
        syncingProfiles = true;
        try {
            profileEditors.clear();
            profileAccordion.getPanes().clear();
            profileSelector.getItems().clear();
            for (ApiProfile profile : settings.getApiProfiles()) {
                ProfileEditor editor = new ProfileEditor(profile, apiKeys.getOrDefault(profile.getId(), ""),
                        profile.getId().equals(settings.getActiveApiProfileId()));
                profileEditors.put(profile.getId(), editor);
                profileAccordion.getPanes().add(editor.pane);
                profileSelector.getItems().add(profile);
            }
            ApiProfile active = findProfile(settings.getActiveApiProfileId());
            profileSelector.getSelectionModel().select(active == null
                    ? profileSelector.getItems().get(0) : active);
            deleteProfileButton.setDisable(profileSelector.getItems().size() <= 1);
        } finally {
            syncingProfiles = false;
        }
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

    private void expandProfile(String id) {
        ProfileEditor editor = profileEditors.get(id);
        if (editor == null) {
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
                    current.pane.setText(headerText(profile, selected));
                }
            }
            profileAccordion.setExpandedPane(editor.pane);
        } finally {
            syncingProfiles = false;
        }
    }

    @FXML
    private void handleAddProfile() {
        String id = UUID.randomUUID().toString();
        ApiProfile profile = new ApiProfile(id, "新配置组", "https://api.openai.com/v1",
                defaultModelField.getText());
        profilesSection.setExpanded(true);
        ProfileEditor editor = new ProfileEditor(profile, "", true);
        profileEditors.put(id, editor);
        profileAccordion.getPanes().add(editor.pane);
        profileSelector.getItems().add(profile);
        profileSelector.getSelectionModel().select(profile);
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
        profileEditors.remove(selected.getId());
        profileSelector.getItems().remove(selected);
        profileAccordion.getPanes().removeIf(pane -> selected.getId().equals(pane.getUserData()));
        ApiProfile replacement = profileSelector.getItems().get(0);
        profileSelector.getSelectionModel().select(replacement);
        expandProfile(replacement.getId());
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
        String activeId = profileSelector.getValue() == null ? null : profileSelector.getValue().getId();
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
        collectPromptInto(settings);
        settings.setShowPhonetic(phoneticCheck.isSelected());
        settings.setShowExplanation(explanationCheck.isSelected());
        settings.setShowExamples(examplesCheck.isSelected());
        settings.validate();
        return settings;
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
        private final TextField modelField = new TextField();
        private final PasswordField apiKeyField = new PasswordField();
        private final CheckBox active = new CheckBox("作为当前使用配置");

        private ProfileEditor(ApiProfile profile, String apiKey, boolean selected) {
            this.id = profile.getId();
            nameField.setText(profile.getName());
            baseUrlField.setText(profile.getBaseURL());
            modelField.setText(profile.getModelName());
            apiKeyField.setText(apiKey == null ? "" : apiKey);
            nameField.getStyleClass().add("mono");
            baseUrlField.getStyleClass().add("mono");
            modelField.getStyleClass().add("mono");
            apiKeyField.getStyleClass().add("mono");
            active.setSelected(selected);
            active.setOnAction(event -> expandProfile(id));
            nameField.textProperty().addListener((obs, old, value) -> {
                ApiProfile item = findProfile(id);
                if (item != null) {
                    item.setName(value);
                    refreshProfileSelector();
                    pane.setText(headerText(item, active.isSelected()));
                }
            });
            VBox content = new VBox(7,
                    labeled("名称", nameField),
                    labeled("API 地址", baseUrlField),
                    labeled("模型", modelField),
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

        private ApiProfile collectProfile() {
            ApiProfile profile = new ApiProfile(id, nameField.getText(), baseUrlField.getText(), modelField.getText());
            return profile;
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
