package com.slizm.trans.desktop;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.awt.MouseInfo;
import java.awt.Point;

public final class Panel {
    private static Stage panelStage;
    private static Label originalLabel;
    private static Label translatedLabel;
    private static PauseTransition hideTransition;
    private static String currentTranslated = "";

    private Panel() {
    }

    public static void show(String originalText, String translatedText) {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(() -> show(originalText, translatedText));
            return;
        }

        ensureStage();
        currentTranslated = translatedText == null ? "" : translatedText;
        originalLabel.setText(originalText == null ? "" : originalText);
        translatedLabel.setText(currentTranslated);

        Point mouse = MouseInfo.getPointerInfo().getLocation();
        double x = mouse.getX() + 20;
        double y = mouse.getY() - 80;
        Rectangle2D bounds = Screen.getPrimary().getVisualBounds();
        x = Math.max(bounds.getMinX() + 8, Math.min(x, bounds.getMaxX() - panelStage.getWidth() - 8));
        y = Math.max(bounds.getMinY() + 8, Math.min(y, bounds.getMaxY() - panelStage.getHeight() - 8));
        panelStage.setX(x);
        panelStage.setY(y);
        panelStage.show();
        panelStage.toFront();

        if (hideTransition != null) {
            hideTransition.stop();
        }
        hideTransition = new PauseTransition(Duration.seconds(8));
        hideTransition.setOnFinished(e -> panelStage.hide());
        hideTransition.play();
    }

    private static void ensureStage() {
        if (panelStage != null) {
            return;
        }

        panelStage = new Stage();
        panelStage.initStyle(StageStyle.UTILITY);
        panelStage.setAlwaysOnTop(true);
        panelStage.setResizable(false);
        panelStage.setWidth(380);
        panelStage.setHeight(280);
        panelStage.setTitle("SlizmTrans");

        originalLabel = new Label();
        originalLabel.setWrapText(true);
        originalLabel.setMaxWidth(340);
        originalLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: #555555;");

        translatedLabel = new Label();
        translatedLabel.setWrapText(true);
        translatedLabel.setMaxWidth(340);
        translatedLabel.setStyle("-fx-font-size: 14px; -fx-font-weight: bold;");

        Button copyButton = new Button("复制译文");
        copyButton.setOnAction(e -> copyToClipboard(currentTranslated));

        VBox root = new VBox(12, originalLabel, translatedLabel, copyButton);
        root.setPadding(new Insets(14));
        root.setStyle("-fx-background-color: white; -fx-effect: dropshadow(three-pass-box, rgba(0,0,0,0.2), 10, 0, 0, 0);");
        panelStage.setScene(new Scene(root));
    }

    private static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text == null ? "" : text);
        Clipboard.getSystemClipboard().setContent(content);
    }
}