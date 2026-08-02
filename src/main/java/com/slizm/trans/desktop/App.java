package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class App extends Application {
    private static final Logger log = LoggerFactory.getLogger(App.class);

    private AppModel appModel;
    private Stage settingsStage;

    @Override
    public void start(Stage primaryStage) {
        try {
            Platform.setImplicitExit(false);
            appModel = new AppModel();
            settingsStage = primaryStage;

            FXMLLoader loader = new FXMLLoader(App.class.getResource("/fxml/SettingsView.fxml"));
            if (loader.getLocation() == null) {
                throw new IllegalStateException("找不到 /fxml/SettingsView.fxml，请确认资源目录正确");
            }
            Parent root = loader.load();
            SettingsController controller = loader.getController();
            controller.setAppModel(appModel);

            primaryStage.setTitle("SlizmTrans 设置");
            primaryStage.setScene(new Scene(root, 520, 620));
            primaryStage.setResizable(false);
            primaryStage.setOnCloseRequest(e -> {
                e.consume();
                primaryStage.hide();
            });

            appModel.setSettingsVisibilityHandler(visible -> {
                if (visible) {
                    primaryStage.show();
                    primaryStage.toFront();
                } else {
                    primaryStage.hide();
                }
            });

            Tray.init(appModel, this::exitApplication);
            appModel.start();
            primaryStage.show();
            log.info("SlizmTrans 已启动");
        } catch (Exception e) {
            log.error("应用启动失败", e);
            throw new RuntimeException("应用启动失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void stop() {
        if (appModel != null) {
            appModel.shutdown();
        }
        Tray.dispose();
    }

    private void exitApplication() {
        Platform.runLater(() -> {
            if (settingsStage != null) {
                settingsStage.hide();
            }
            Platform.exit();
            System.exit(0);
        });
    }

    public static void main(String[] args) {
        launch(args);
    }
}