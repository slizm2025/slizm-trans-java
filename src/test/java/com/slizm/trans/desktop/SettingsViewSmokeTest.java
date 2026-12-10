package com.slizm.trans.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.AppModel;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.storage.FileSecretStore;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.ApiProfile;
import com.slizm.trans.model.PromptPresets;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Accordion;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设置页 FXML 冒烟测试：FXML 结构错误（属性名拼错、@FXML 字段对不上、控制器初始化抛异常）
 * 编译期发现不了，只能真实加载一次。无显示环境（headless CI）时跳过。
 */
class SettingsViewSmokeTest {

    @Test
    void settingsViewLoadsWithController() throws Exception {
        try {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(started::countDown);
            Assumptions.assumeTrue(started.await(10, TimeUnit.SECONDS), "JavaFX 启动超时");
        } catch (IllegalStateException alreadyRunning) {
            // toolkit 已由其他测试启动，直接复用
        } catch (Throwable headless) {
            Assumptions.assumeTrue(false, "JavaFX 环境不可用: " + headless);
        }

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Object> controller = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(SettingsViewSmokeTest.class.getResource("/fxml/SettingsView.fxml"));
                Object root = loader.load();
                assertNotNull(root);
                TitledPane profilesSection = (TitledPane) loader.getNamespace().get("profilesSection");
                TitledPane promptSection = (TitledPane) loader.getNamespace().get("promptSection");
                HBox outputOptions = (HBox) loader.getNamespace().get("outputOptions");
                assertNotNull(profilesSection);
                assertNotNull(promptSection);
                assertNotNull(outputOptions);
                assertFalse(profilesSection.isExpanded());
                assertFalse(promptSection.isExpanded());
                assertEquals(3, outputOptions.getChildren().size());
                controller.set(loader.getController());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "FXML 加载超时");
        if (failure.get() != null) {
            throw new AssertionError("SettingsView.fxml 加载失败", failure.get());
        }
        assertNotNull(controller.get(), "fx:controller 未注入");
        assertTrue(controller.get() instanceof SettingsController);
    }

    @Test
    void settingsPageShowsUpdatedBuiltInTechnicalTokenPrompt(@TempDir Path tempDir) throws Exception {
        ensureJavaFxStarted();
        Path settingsPath = tempDir.resolve("settings.json");
        SettingsStore settingsStore = new SettingsStore(settingsPath);
        FileSecretStore secretStore = new FileSecretStore(tempDir.resolve("api-key.dat"));
        AppModel appModel = new AppModel(
                settingsStore,
                secretStore,
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new GlobalHotkeyService());

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<String> prompt = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(SettingsViewSmokeTest.class.getResource("/fxml/SettingsView.fxml"));
                loader.load();
                SettingsController controller = loader.getController();
                controller.setAppModel(appModel);
        TextArea promptArea = (TextArea) loader.getNamespace().get("promptArea");
                ComboBox<?> profileSelector = (ComboBox<?>) loader.getNamespace().get("profileSelector");
                Accordion profileAccordion = (Accordion) loader.getNamespace().get("profileAccordion");
                assertNotNull(profileSelector);
                assertNotNull(profileAccordion);
                assertTrue(profileAccordion.getPanes().size() == 1);
                prompt.set(promptArea.getText());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "设置页提示词加载超时");
        appModel.shutdown();
        if (failure.get() != null) {
            throw new AssertionError("设置页提示词加载失败", failure.get());
        }
        assertNotNull(prompt.get());
        // 展示的正文就是实际保存并发送的模板；技术术语规则已改为运行时按输入追加，
        // 不再写进模板（否则每个短单词都要背 150+ token）。
        assertEquals(PromptPresets.GENERAL.template(), prompt.get());
        assertTrue(prompt.get().contains("{source}"));
        assertTrue(prompt.get().contains("{target}"));
        assertFalse(prompt.get().contains("When the selected text is a standalone technical term or identifier"));
    }

    @Test
    void profileEditorSupportsSelectionCollapseAddDeleteAndBufferedEditing(@TempDir Path tempDir)
            throws Exception {
        ensureJavaFxStarted();
        AppModel appModel = new AppModel(
                new SettingsStore(tempDir.resolve("settings.json")),
                new FileSecretStore(tempDir.resolve("api-key.dat")),
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new GlobalHotkeyService());

        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(SettingsViewSmokeTest.class.getResource("/fxml/SettingsView.fxml"));
                loader.load();
                SettingsController controller = loader.getController();
                controller.setAppModel(appModel);
                // 挂到 Scene 并强制 CSS：模型下拉（可编辑 ComboBox）的文本编辑器
                // 要等 skin 初始化才存在，未入景的树不会应用皮肤。
                javafx.scene.Parent settingsRoot = loader.getRoot();
                javafx.scene.Scene scene = new javafx.scene.Scene(settingsRoot);
                settingsRoot.applyCss();
                settingsRoot.layout();

                @SuppressWarnings("unchecked")
                ComboBox<ApiProfile> selector = (ComboBox<ApiProfile>) loader.getNamespace().get("profileSelector");
                Accordion accordion = (Accordion) loader.getNamespace().get("profileAccordion");
                TextField defaultModel = (TextField) loader.getNamespace().get("defaultModelField");
                Button add = (Button) loader.getNamespace().get("addProfileButton");
                Button delete = (Button) loader.getNamespace().get("deleteProfileButton");
                assertEquals(1, selector.getItems().size());
                assertEquals(1, accordion.getPanes().size());
                assertNotNull(defaultModel);
                assertTrue(accordion.getExpandedPane() != null, "当前配置组应默认展开");

                defaultModel.setText("new-profile-model");
                add.fire();
                assertEquals(2, selector.getItems().size());
                assertEquals(2, accordion.getPanes().size());
                TitledPane addedPane = accordion.getExpandedPane();
                assertNotNull(addedPane, "新增配置组应自动展开");
                assertEquals(selector.getValue().getId(), addedPane.getUserData());

                java.util.List<TextField> textFields = findDescendants(addedPane, TextField.class);
                TextField name = textFields.get(0);
                TextField baseUrl = textFields.get(1);
                PasswordField key = findDescendant(addedPane, PasswordField.class);
                // 模型字段是可编辑 ComboBox，编辑器文本即当前值（选中与手工输入都落在这里）。
                ComboBox<String> modelBox = modelBoxOf(addedPane);
                assertNotNull(modelBox, "模型下拉应存在");
                assertNotNull(name);
                assertNotNull(baseUrl);
                assertEquals("new-profile-model", modelBox.getEditor().getText());
                assertNotNull(key);
                name.setText("备用网关");
                baseUrl.setText("https://backup.example/v1");
                modelBox.getEditor().setText("backup-model");
                key.setText("key-two");

                addedPane.setExpanded(false);
                assertFalse(addedPane.isExpanded());
                assertEquals(addedPane.getUserData(), selector.getValue().getId(),
                        "折叠不应从选择器移除配置组");

                selector.getSelectionModel().select(0);
                assertTrue(accordion.getExpandedPane() != null);
                assertEquals(selector.getValue().getId(), accordion.getExpandedPane().getUserData());
                assertFalse(addedPane.isExpanded(), "切换到其他组后原组应保持折叠");

                selector.getSelectionModel().select(1);
                java.util.List<TextField> reloadedFields = findDescendants(addedPane, TextField.class);
                assertEquals("备用网关", reloadedFields.get(0).getText());
                assertEquals("https://backup.example/v1", reloadedFields.get(1).getText());
                assertEquals("backup-model", modelBoxOf(addedPane).getEditor().getText());
                assertEquals("备用网关", addedPane.getText());

                delete.fire();
                assertEquals(1, selector.getItems().size());
                assertEquals(1, accordion.getPanes().size());
                assertTrue(delete.isDisabled(), "最后一个配置组不能删除");
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "配置组交互测试超时");
        appModel.shutdown();
        if (failure.get() != null) {
            throw new AssertionError("配置组交互测试失败", failure.get());
        }
    }

    @Test
    void doubleAltAndCombinationRemainIndependentAfterSaveAndReload(@TempDir Path tempDir) throws Exception {
        ensureJavaFxStarted();
        Path settingsPath = tempDir.resolve("settings.json");
        SettingsStore settingsStore = new SettingsStore(settingsPath);
        FileSecretStore secretStore = new FileSecretStore(tempDir.resolve("api-key.dat"));
        AppModel appModel = new AppModel(
                settingsStore,
                secretStore,
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new GlobalHotkeyService() {
                    @Override
                    public synchronized boolean register(
                            com.slizm.trans.model.HotkeyConfiguration configuration,
                            boolean doubleAltEnabled, java.util.function.LongConsumer callback) {
                        return true;
                    }
                });

        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(SettingsViewSmokeTest.class.getResource("/fxml/SettingsView.fxml"));
                loader.load();
                SettingsController controller = loader.getController();
                controller.setAppModel(appModel);

                CheckBox doubleAltCheck = (CheckBox) loader.getNamespace().get("doubleAltCheck");
                TextField hotkeyField = (TextField) loader.getNamespace().get("hotkeyField");
                Button recordButton = (Button) loader.getNamespace().get("recordHotkeyButton");
                assertNotNull(doubleAltCheck);
                assertNotNull(hotkeyField);
                assertNotNull(recordButton);

                // 1. 默认设置加载（ALT+D）：未勾选双击 Alt，录制按钮可用
                assertFalse(doubleAltCheck.isSelected());
                assertEquals("ALT+D", hotkeyField.getText());
                assertFalse(recordButton.isDisabled());

                // 2. 模拟录制了自定义快捷键 CTRL+SHIFT+T
                hotkeyField.setText("CTRL+SHIFT+T");

                // 3. Enable double Alt without replacing or disabling the combination.
                doubleAltCheck.setSelected(true);
                doubleAltCheck.getOnAction().handle(new javafx.event.ActionEvent());
                assertEquals("CTRL+SHIFT+T", hotkeyField.getText());
                assertFalse(recordButton.isDisabled());

                var collect = SettingsController.class.getDeclaredMethod("collectSettings");
                collect.setAccessible(true);
                var candidate = (com.slizm.trans.model.TranslationSettings) collect.invoke(controller);
                assertEquals("CTRL+SHIFT+T", candidate.getHotkey());
                assertTrue(candidate.isDoubleAltEnabled());

                // 4. 取消勾选双击 Alt：应回显默认或上次组合键
                doubleAltCheck.setSelected(false);
                doubleAltCheck.getOnAction().handle(new javafx.event.ActionEvent());
                assertFalse(recordButton.isDisabled());
                assertEquals("CTRL+SHIFT+T", hotkeyField.getText());

                // 5. Save both options and reload.
                candidate = (com.slizm.trans.model.TranslationSettings) collect.invoke(controller);
                assertFalse(candidate.isDoubleAltEnabled());
                assertEquals("CTRL+SHIFT+T", candidate.getHotkey());
                com.slizm.trans.model.TranslationSettings altSettings = appModel.getSettings().copy();
                altSettings.setHotkey("CTRL+SHIFT+T");
                altSettings.setDoubleAltEnabled(true);
                altSettings.setSelectionHttpEnabled(false);
                var keys = java.util.Map.of(altSettings.getActiveApiProfileId(), "test-key");
                appModel.saveSettings(altSettings, keys);
                controller.setAppModel(appModel);
                assertTrue(doubleAltCheck.isSelected());
                assertEquals("CTRL+SHIFT+T", hotkeyField.getText());
                assertFalse(recordButton.isDisabled());

                // 6. 重置回普通快捷键再 loadFromModel
                altSettings.setHotkey("ALT+D");
                altSettings.setDoubleAltEnabled(false);
                appModel.saveSettings(altSettings, keys);
                controller.setAppModel(appModel);
                assertFalse(doubleAltCheck.isSelected());
                assertEquals("ALT+D", hotkeyField.getText());
                assertFalse(recordButton.isDisabled());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "双击 Alt 模式切换测试超时");
        appModel.shutdown();
        if (failure.get() != null) {
            throw new AssertionError("双击 Alt 模式切换测试失败", failure.get());
        }
    }

    private static <T extends Node> T findDescendant(Node root, Class<T> type) {
        if (root == null) {
            return null;
        }
        if (type.isInstance(root)) {
            return type.cast(root);
        }
        if (root instanceof TitledPane titledPane) {
            T found = findDescendant(titledPane.getContent(), type);
            if (found != null) {
                return found;
            }
        }
        if (root instanceof javafx.scene.Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                T found = findDescendant(child, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 配置组面板里的模型下拉（面板内唯一的 ComboBox）。 */
    @SuppressWarnings("unchecked")
    private static ComboBox<String> modelBoxOf(Node pane) {
        return (ComboBox<String>) findDescendant(pane, ComboBox.class);
    }

    private static <T extends Node> java.util.List<T> findDescendants(
            Node root,
            Class<T> type) {
        java.util.List<T> matches = new java.util.ArrayList<>();
        collectDescendants(root, type, matches);
        return matches;
    }

    private static <T extends Node> void collectDescendants(
            Node root,
            Class<T> type,
            java.util.List<T> matches) {
        if (root == null) {
            return;
        }
        if (type.isInstance(root)) {
            matches.add(type.cast(root));
        }
        if (root instanceof TitledPane titledPane) {
            collectDescendants(titledPane.getContent(), type, matches);
        }
        if (root instanceof javafx.scene.Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collectDescendants(child, type, matches);
            }
        }
    }

    private static void ensureJavaFxStarted() throws Exception {
        try {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(started::countDown);
            Assumptions.assumeTrue(started.await(10, TimeUnit.SECONDS), "JavaFX 启动超时");
        } catch (IllegalStateException alreadyRunning) {
            // toolkit 已由其它测试启动，直接复用
        } catch (Throwable headless) {
            Assumptions.assumeTrue(false, "JavaFX 环境不可用: " + headless);
        }
    }

}
