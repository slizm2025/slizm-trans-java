package com.slizm.trans.desktop;

import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

public class HotkeyRecorder {
    private static final Set<KeyCode> MODIFIERS = EnumSet.of(
            KeyCode.CONTROL, KeyCode.ALT, KeyCode.SHIFT, KeyCode.META, KeyCode.SHORTCUT, KeyCode.COMMAND, KeyCode.WINDOWS);

    private final Stage stage;
    private final Set<KeyCode> pressed = EnumSet.noneOf(KeyCode.class);
    private Consumer<String> onRecorded = hotkey -> {
    };
    private boolean recording;

    public HotkeyRecorder() {
        stage = new Stage(StageStyle.UTILITY);
        stage.setTitle("录制快捷键");
        stage.setAlwaysOnTop(true);
        stage.setWidth(280);
        stage.setHeight(120);
        StackPane root = new StackPane(new javafx.scene.control.Label("请按下快捷键组合..."));
        Scene scene = new Scene(root);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::onKeyPressed);
        scene.addEventFilter(KeyEvent.KEY_RELEASED, this::onKeyReleased);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> stop());
    }

    public void setOnRecorded(Consumer<String> onRecorded) {
        this.onRecorded = onRecorded == null ? hotkey -> {
        } : onRecorded;
    }

    public void start() {
        recording = true;
        pressed.clear();
        if (!stage.isShowing()) {
            stage.show();
        }
        stage.requestFocus();
    }

    public void stop() {
        recording = false;
        pressed.clear();
        stage.hide();
    }

    public boolean isRecording() {
        return recording;
    }

    private void onKeyPressed(KeyEvent event) {
        if (!recording) {
            return;
        }
        event.consume();
        KeyCode code = event.getCode();
        if (code == KeyCode.ESCAPE) {
            stop();
            return;
        }
        pressed.add(normalize(code));

        boolean hasModifier = pressed.stream().anyMatch(MODIFIERS::contains);
        KeyCode primary = pressed.stream().filter(c -> !MODIFIERS.contains(c)).findFirst().orElse(null);
        if (hasModifier && primary != null) {
            String hotkey = format(pressed, primary);
            stop();
            onRecorded.accept(hotkey);
        }
    }

    private void onKeyReleased(KeyEvent event) {
        if (!recording) {
            return;
        }
        event.consume();
        pressed.remove(normalize(event.getCode()));
    }

    private static KeyCode normalize(KeyCode code) {
        if (code == KeyCode.SHORTCUT || code == KeyCode.COMMAND || code == KeyCode.WINDOWS) {
            return KeyCode.META;
        }
        return code;
    }

    private static String format(Set<KeyCode> keys, KeyCode primary) {
        StringBuilder sb = new StringBuilder();
        if (keys.contains(KeyCode.CONTROL)) {
            append(sb, "CTRL");
        }
        if (keys.contains(KeyCode.ALT)) {
            append(sb, "ALT");
        }
        if (keys.contains(KeyCode.SHIFT)) {
            append(sb, "SHIFT");
        }
        if (keys.contains(KeyCode.META)) {
            append(sb, "WIN");
        }
        append(sb, toToken(primary));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String token) {
        if (!sb.isEmpty()) {
            sb.append('+');
        }
        sb.append(token);
    }

    private static String toToken(KeyCode code) {
        if (code.isLetterKey() || code.isDigitKey()) {
            return code.getName().toUpperCase(Locale.ROOT);
        }
        if (code.isFunctionKey()) {
            return code.getName().toUpperCase(Locale.ROOT);
        }
        return switch (code) {
            case SPACE -> "SPACE";
            case ENTER -> "ENTER";
            case TAB -> "TAB";
            case UP -> "UP";
            case DOWN -> "DOWN";
            case LEFT -> "LEFT";
            case RIGHT -> "RIGHT";
            default -> code.getName().toUpperCase(Locale.ROOT).replace(' ', '_');
        };
    }
}