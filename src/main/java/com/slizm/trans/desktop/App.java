package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import com.slizm.trans.infrastructure.windows.WindowsDarkTitleBar;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

public class App extends Application {
    private static final Logger log = LoggerFactory.getLogger(App.class);
    private static final String SETTINGS_WINDOW_TITLE = "SlizmTrans 设置";
    private static final int[] ICON_SIZES = {16, 24, 32, 48, 64, 128, 256};

    private AppModel appModel;
    private Stage settingsStage;
    private final AtomicBoolean shutdownStarted = new AtomicBoolean(false);

    /** 任务栏与标题栏图标：多尺寸都给，系统按 DPI 挑最合适的。 */
    private static void loadStageIcons(Stage stage) {
        for (int size : ICON_SIZES) {
            URL url = App.class.getResource("/icons/app-" + size + ".png");
            if (url != null) {
                stage.getIcons().add(new Image(url.toExternalForm()));
            }
        }
    }

    @Override
    public void start(Stage primaryStage) {
        try {
            Platform.setImplicitExit(false);
            appModel = new AppModel();
            settingsStage = primaryStage;
            Panel.setOwnerWindow(primaryStage);

            FXMLLoader loader = new FXMLLoader(App.class.getResource("/fxml/SettingsView.fxml"));
            if (loader.getLocation() == null) {
                throw new IllegalStateException("找不到 /fxml/SettingsView.fxml，请确认资源目录正确");
            }
            Parent root = loader.load();
            SettingsController controller = loader.getController();
            controller.setAppModel(appModel);

            // 悬浮面板的语言快切通过桥接回到 AppModel：保存配置并按需重译。
            Panel.setLanguageBridge(new Panel.LanguageBridge() {
                @Override
                public String sourceLanguage() {
                    return appModel.getSettings().getSourceLanguage();
                }

                @Override
                public String targetLanguage() {
                    return appModel.getSettings().getTargetLanguage();
                }

                @Override
                public String promptPresetId() {
                    return appModel.getSettings().getPromptPreset();
                }

                @Override
                public void languagesChanged(String source, String target, String retranslateText) {
                    appModel.applyQuickLanguages(source, target, retranslateText);
                }
            });

            primaryStage.setTitle(SETTINGS_WINDOW_TITLE);
            primaryStage.setScene(new Scene(root, 560, 800));
            // 内容区带滚动，窗口允许缩放以适配小屏幕。
            primaryStage.setResizable(true);
            primaryStage.setMinWidth(520);
            primaryStage.setMinHeight(480);
            loadStageIcons(primaryStage);
            // 原生标题栏切深色：HWND 在每次 show 之后才有效，重复应用无副作用。
            primaryStage.showingProperty().addListener((obs, was, showing) -> {
                if (showing) {
                    Platform.runLater(() -> WindowsDarkTitleBar.apply(SETTINGS_WINDOW_TITLE));
                }
            });
            primaryStage.setOnCloseRequest(e -> {
                e.consume();
                primaryStage.hide();
            });

            appModel.setSettingsVisibilityHandler(visible -> {
                if (visible) {
                    // 面板上可能刚快捷切换过语言，重新打开设置时按当前配置刷新。
                    controller.loadFromModel();
                    primaryStage.show();
                    primaryStage.toFront();
                } else {
                    primaryStage.hide();
                }
            });

            Tray.init(appModel, this::exitApplication, primaryStage);
            // 启动阶段预建悬浮面板舞台，把首次划词的 Stage 初始化延迟提前消化。
            Panel.prepare();
            appModel.start();
            // 已配置过 API Key 时静默启动到托盘；仅首次运行（未配置）才弹出设置窗口引导配置。
            boolean needsSetup = appModel.getApiKey() == null || appModel.getApiKey().isBlank();
            if (needsSetup) {
                primaryStage.show();
            } else {
                log.info("检测到已有配置，启动到系统托盘（双击托盘图标可打开设置）");
            }
            log.info("SlizmTrans 已启动");
        } catch (Exception e) {
            log.error("应用启动失败", e);
            throw new RuntimeException("应用启动失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void stop() {
        shutdownResources();
    }

    private void exitApplication() {
        Platform.runLater(() -> {
            if (settingsStage != null) {
                settingsStage.hide();
            }
            shutdownResources();
            Platform.exit();
        });
    }

    private void shutdownResources() {
        if (!shutdownStarted.compareAndSet(false, true)) {
            return;
        }
        // 每个清理步骤独立容错：前一环抛异常不能阻断后面的释放，
        // 否则托盘图标、热键钩子、侧车进程都会漏掉。
        try {
            if (appModel != null) {
                appModel.shutdown();
            }
        } catch (Exception e) {
            log.warn("关闭应用模型失败: {}", e.toString());
        }
        try {
            Panel.dispose();
        } catch (Exception e) {
            log.warn("销毁悬浮面板失败: {}", e.toString());
        }
        try {
            Tray.dispose();
        } catch (Exception e) {
            log.warn("销毁托盘失败: {}", e.toString());
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
