package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import com.slizm.trans.infrastructure.windows.WindowsDarkTitleBar;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.LanguageOption;
import com.slizm.trans.model.LanguageOptions;
import com.slizm.trans.model.PromptPreset;
import com.slizm.trans.model.PromptPresets;
import com.slizm.trans.model.TranslationSettings;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class SettingsController {
    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    /** 下拉框里代表"自定义"的哨兵项，模板正文以 promptArea 中的内容为准。 */
    private static final PromptPreset CUSTOM_SENTINEL = new PromptPreset(PromptPresets.CUSTOM_ID, "自定义", "");

    @FXML private TextField baseUrlField;
    @FXML private PasswordField apiKeyField;
    @FXML private TextField modelField;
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

    @FXML
    private void initialize() {
        configureLanguageBox(targetLanguageBox, LanguageOptions.targets());
        configureLanguageBox(sourceLanguageBox, LanguageOptions.sources());
        configurePromptControls();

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
        baseUrlField.setText(settings.getBaseURL());
        apiKeyField.setText(appModel.getApiKey());
        modelField.setText(settings.getModelName());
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
            String apiKey = apiKeyField.getText();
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
            String hotkeyWarning = appModel.saveSettings(candidate, apiKeyField.getText());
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
        settings.setBaseURL(baseUrlField.getText());
        settings.setModelName(modelField.getText());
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
        if (baseUrlField.getScene() != null && baseUrlField.getScene().getWindow() != null) {
            alert.initOwner(baseUrlField.getScene().getWindow());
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
}
