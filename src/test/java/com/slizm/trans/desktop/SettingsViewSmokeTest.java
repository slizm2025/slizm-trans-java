package com.slizm.trans.desktop;

import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

    @AfterAll
    static void tearDown() {
        Platform.exit();
    }
}
