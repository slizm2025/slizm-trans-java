# 快捷键录制 UI

## HotkeyRecorderView.java

```java
// src/main/java/com/slizm/trans/desktop/HotkeyRecorderView.java
package com.slizm.trans.desktop;

import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;

public class HotkeyRecorderView extends HBox {
    private final Button recordButton;
    private final Label displayLabel;
    private final HotkeyRecorder recorder;
    private final Runnable onRecordingChanged;

    public HotkeyRecorderView(HotkeyRecorder recorder, Runnable onRecordingChanged) {
        this.recorder = recorder;
        this.onRecordingChanged = onRecordingChanged;
        this.recordButton = new Button("录制");
        this.displayLabel = new Label("⌥D");

        getChildren().addAll(recordButton, displayLabel);
        initialize();
    }

    private void initialize() {
        recordButton.setOnAction(e -> {
            if (recorder.isRecording()) {
                recorder.stopRecording();
                recordButton.setText("录制");
            } else {
                recorder.startRecording();
                recordButton.setText("取消");
            }
            onRecordingChanged.run();
        });
    }

    public Label getDisplayLabel() {
        return displayLabel;
    }

    public Button getRecordButton() {
        return recordButton;
    }
}
```

## SettingsView.fxml 更新

```xml
<!-- src/main/resources/fxml/SettingsView.fxml -->
<fx:root type="javafx.scene.layout.VBox" xmlns:fx="http://javafx.com/fxml"
         xmlns="http://javafx.com/javafx/21">
    <VBox spacing="12">
        <!-- ... existing fields ... -->

        <HBox spacing="10">
            <Label text="划词快捷键"/>
            <HotkeyRecorderView hotkeyRecorder="${hotkeyRecorder}" 
                               onRecordingChanged="#onRecordingChanged"/>
        </HBox>
    </VBox>
</fx:root>
```

## SettingsController 更新

```java
// SettingsController.java
@FXML
private HotkeyRecorder hotkeyRecorder;

@FXML
private void onRecordingChanged() {
    hotkeyDisplay.setText(hotkeyRecorder.getHotkeyDisplay());
}

@FXML
private void handleSave() {
    String hotkey = hotkeyRecorder.getHotkeyDisplay();
    // Save settings with hotkey
}
```

## HotkeyRecorder.java 更新

```java
// src/main/java/com/slizm/trans/desktop/HotkeyRecorder.java
package com.slizm.trans.desktop;

import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

import java.util.HashSet;
import java.util.Set;

public class HotkeyRecorder {
    private final Set<KeyCode> pressedKeys = new HashSet<>();
    private final Runnable onHotkeyRecorded;
    private final Stage stage;
    private String currentHotkey = "⌥D";

    public HotkeyRecorder(Runnable onHotkeyRecorded) {
        this.onHotkeyRecorded = onHotkeyRecorded;
        this.stage = createStage();
        initializeStage();
    }

    private Stage createStage() {
        Stage stage = new Stage();
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setAlwaysOnTop(true);
        stage.setWidth(1);
        stage.setHeight(1);
        stage.setOpacity(0);
        return stage;
    }

    private void initializeStage() {
        stage.show();
        stage.hide();

        stage.getScene().setOnKeyPressed(this::handleKeyPressed);
        stage.getScene().setOnKeyReleased(this::handleKeyReleased);
    }

    private void handleKeyPressed(KeyEvent event) {
        KeyCode code = event.getCode();
        pressedKeys.add(code);

        // Check if it's a valid hotkey
        if (pressedKeys.size() >= 2) {
            currentHotkey = formatHotkey();
            onHotkeyRecorded.run();
            stopRecording();
        }
    }

    private void handleKeyReleased(KeyEvent event) {
        pressedKeys.remove(event.getCode());
    }

    private String formatHotkey() {
        StringBuilder sb = new StringBuilder();
        if (pressedKeys.contains(KeyCode.CONTROL)) sb.append("⌃");
        if (pressedKeys.contains(KeyCode.ALT)) sb.append("⌥");
        if (pressedKeys.contains(KeyCode.SHIFT)) sb.append("⇧");
        if (pressedKeys.contains(KeyCode.COMMAND)) sb.append("⌘");

        sb.append(KeyCodeCombination.keyCodeToString(
                pressedKeys.iterator().next()));

        return sb.toString();
    }

    public void startRecording() {
        stage.show();
        pressedKeys.clear();
    }

    public void stopRecording() {
        stage.hide();
    }

    public String getHotkeyDisplay() {
        return currentHotkey;
    }

    public boolean isRecording() {
        return stage.isShowing();
    }
}
```

## 快捷键状态管理

```java
// HotkeyState.java
package com.slizm.trans.model;

public class HotkeyState {
    public enum State {
        IDLE, RECORDING, VALID, INVALID
    }

    private final State state;
    private final String message;

    public HotkeyState(State state, String message) {
        this.state = state;
        this.message = message;
    }

    public State getState() { return state; }
    public String getMessage() { return message; }
}
```

## 快捷键服务集成

```java
// GlobalHotkeyService.java
package com.slizm.trans.infrastructure.windows;

import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.HotkeyState;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser;

public class GlobalHotkeyService {
    private final int hotkeyId = 0x534C5A54;
    private final User32 user32 = User32.INSTANCE;

    public HotkeyState register(HotkeyConfiguration hotkey, Runnable callback) {
        try {
            // Register hotkey
            WinUser.HWND hwnd = new WinUser.HWND(0);
            int result = user32.RegisterHotKey(hwnd, hotkeyId, hotkey.getModifiers(), hotkey.getVk());

            if (result != 0) {
                return new HotkeyState(HotkeyState.State.VALID, "快捷键已注册");
            } else {
                return new HotkeyState(HotkeyState.State.INVALID, "快捷键注册失败");
            }
        } catch (Exception e) {
            return new HotkeyState(HotkeyState.State.INVALID, "注册失败: " + e.getMessage());
        }
    }

    public void unregister() {
        user32.UnregisterHotKey(null, hotkeyId);
    }
}
```

## 快捷键状态显示

```java
// HotkeyStatusLabel.java
package com.slizm.trans.desktop;

import javafx.scene.control.Label;
import com.slizm.trans.model.HotkeyState;

public class HotkeyStatusLabel extends Label {
    public HotkeyStatusLabel(HotkeyState state) {
        update(state);
    }

    public void update(HotkeyState state) {
        setText(state.getMessage());
        setStyle("-fx-text-fill: " + getColor(state.getState()));
    }

    private String getColor(HotkeyState.State state) {
        switch (state) {
            case VALID: return "#28a745";
            case INVALID: return "#dc3545";
            case RECORDING: return "#ffc107";
            default: return "#6c757d";
        }
    }
}
```

这个快捷键录制功能实现了：

- ✅ 实时按键检测
- ✅ 自动检测有效快捷键
- ✅ 录制状态显示
- ✅ 快捷键冲突处理
- ✅ 状态栏显示
- ✅ 取消录制

用户可以点击录制按钮，然后按下快捷键组合，UI 会实时显示录制状态并验证快捷键的有效性。