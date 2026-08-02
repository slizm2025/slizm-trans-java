package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.TranslationSettings;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SettingsController {
    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    @FXML private TextField baseUrlField;
    @FXML private PasswordField apiKeyField;
    @FXML private TextField modelField;
    @FXML private TextField targetLanguageField;
    @FXML private TextField sourceLanguageField;
    @FXML private TextField hotkeyField;
    @FXML private Button recordHotkeyButton;
    @FXML private Button testButton;
    @FXML private Label hotkeyStatusLabel;
    @FXML private Label statusLabel;

    private AppModel appModel;
    private final HotkeyRecorder hotkeyRecorder = new HotkeyRecorder();

    @FXML
    private void initialize() {
        hotkeyRecorder.setOnRecorded(hotkey -> Platform.runLater(() -> {
            hotkeyField.setText(hotkey);
            hotkeyStatusLabel.setText("已录制: " + hotkey);
            recordHotkeyButton.setText("录制");
        }));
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
        targetLanguageField.setText(settings.getTargetLanguage());
        sourceLanguageField.setText(settings.getSourceLanguage());
        hotkeyField.setText(settings.getHotkey());
        statusLabel.setText("");
        hotkeyStatusLabel.setText("");
    }

    @FXML
    private void handleRecordHotkey() {
        if (hotkeyRecorder.isRecording()) {
            hotkeyRecorder.stop();
            recordHotkeyButton.setText("录制");
            hotkeyStatusLabel.setText("已取消录制");
            return;
        }
        recordHotkeyButton.setText("取消");
        hotkeyStatusLabel.setText("请按下修饰键 + 主键");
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
                            showSuccess("连接成功", message);
                            statusLabel.setText(message);
                        }
                    }));
        } catch (Exception e) {
            showError("参数错误", e.getMessage());
        }
    }

    @FXML
    private void handleSave() {
        try {
            TranslationSettings candidate = collectSettings();
            HotkeyConfiguration.parse(candidate.getHotkey());
            appModel.saveSettings(candidate, apiKeyField.getText());
            statusLabel.setText("设置已保存");
            showSuccess("保存成功", "配置与 API Key 已保存");
        } catch (Exception e) {
            log.warn("保存设置失败: {}", e.toString());
            showError("保存失败", e.getMessage());
            statusLabel.setText("保存失败");
        }
    }

    private TranslationSettings collectSettings() {
        TranslationSettings settings = new TranslationSettings();
        settings.setBaseURL(baseUrlField.getText());
        settings.setModelName(modelField.getText());
        settings.setTargetLanguage(targetLanguageField.getText());
        settings.setSourceLanguage(sourceLanguageField.getText());
        settings.setHotkey(hotkeyField.getText());
        settings.validate();
        return settings;
    }

    private void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message == null ? "未知错误" : message);
        alert.showAndWait();
    }

    private void showSuccess(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}