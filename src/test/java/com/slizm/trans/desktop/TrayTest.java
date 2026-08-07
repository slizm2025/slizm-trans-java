package com.slizm.trans.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.AppModel;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.storage.FileSecretStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.ContextMenu;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.awt.Canvas;
import java.awt.SystemTray;
import java.awt.event.MouseEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrayTest {
    @TempDir
    Path tempDir;

    @Test
    void treatsWindowsSecondaryButtonAsTrayPopupEvenWithoutPopupTriggerFlag() {
        MouseEvent event = new MouseEvent(
                new Canvas(),
                MouseEvent.MOUSE_RELEASED,
                0L,
                0,
                12,
                20,
                1,
                false,
                MouseEvent.BUTTON3);

        assertTrue(Tray.isSecondaryClick(event));
    }

    @Test
    void doesNotTreatPrimaryButtonAsTrayPopup() {
        MouseEvent event = new MouseEvent(
                new Canvas(),
                MouseEvent.MOUSE_RELEASED,
                0L,
                0,
                12,
                20,
                1,
                false,
                MouseEvent.BUTTON1);

        assertFalse(Tray.isSecondaryClick(event));
    }

    @Test
    void unicodePopupContainsManualExitAction() {
        assertEquals(List.of("翻译当前选区", "打开设置", "退出 SlizmTrans"), Tray.menuLabels());
    }

    @Test
    void trayPopupOpensAboveAndLeftOfPointer() {
        Point2D position = Tray.popupPosition(
                900, 700, 180, 100,
                new Rectangle2D(0, 0, 1_000, 800));

        assertEquals(new Point2D(720, 600), position);
    }

    @Test
    void trayPopupPositionIsClampedToVisibleScreen() {
        Rectangle2D screen = new Rectangle2D(100, 200, 800, 600);

        assertEquals(new Point2D(100, 200),
                Tray.popupPosition(120, 220, 180, 100, screen));
        assertEquals(new Point2D(720, 700),
                Tray.popupPosition(950, 850, 180, 100, screen));
    }

    @Test
    void showsFirstTrayPopupOnScreenBeforeSettingsWindowIsShown() throws Exception {
        Assumptions.assumeTrue(SystemTray.isSupported(), "当前环境不支持系统托盘");
        ensureJavaFxStarted();

        AppModel model = new AppModel(
                new com.slizm.trans.infrastructure.storage.SettingsStore(tempDir.resolve("settings.json")),
                new FileSecretStore(tempDir.resolve("api-key.dat")),
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new GlobalHotkeyService());
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Stage> owner = new AtomicReference<>();
        try {
            Platform.runLater(() -> {
                try {
                    Stage settingsOwner = new Stage();
                    owner.set(settingsOwner);
                    Tray.init(model, () -> { }, settingsOwner);

                    Field field = Tray.class.getDeclaredField("popupOwnerStage");
                    field.setAccessible(true);
                    Stage popupOwner = (Stage) field.get(null);
                    assertTrue(popupOwner != null && popupOwner.isShowing(),
                            "设置页未显示时也应提前准备托盘 popup owner");
                    assertFalse(settingsOwner.isShowing(), "回归场景中设置页不得提前显示");
                    assertFalse(Screen.getScreensForRectangle(
                                    popupOwner.getX(), popupOwner.getY(),
                                    popupOwner.getWidth(), popupOwner.getHeight()).isEmpty(),
                            "托盘 popup owner 必须位于真实屏幕内以继承正确的 DPI");

                    Rectangle2D visualBounds = Screen.getPrimary().getVisualBounds();
                    int screenX = (int) visualBounds.getMaxX() - 8;
                    int screenY = (int) visualBounds.getMaxY() - 8;
                    Method showMenuAt = Tray.class.getDeclaredMethod("showMenuAt", int.class, int.class);
                    showMenuAt.setAccessible(true);
                    showMenuAt.invoke(null, screenX, screenY);
                    Field menuField = Tray.class.getDeclaredField("popupMenu");
                    menuField.setAccessible(true);
                    ContextMenu menu = (ContextMenu) menuField.get(null);
                    assertTrue(menu != null && menu.isShowing(),
                            "设置页未显示时首次右击也应能够展示托盘菜单");
                    assertTrue(menu.getX() >= visualBounds.getMinX()
                                    && menu.getY() >= visualBounds.getMinY()
                                    && menu.getX() + menu.getWidth() <= visualBounds.getMaxX()
                                    && menu.getY() + menu.getHeight() <= visualBounds.getMaxY(),
                            "首次托盘菜单必须完整显示在屏幕可视区域内");
                } catch (Throwable t) {
                    failure.set(t);
                } finally {
                    done.countDown();
                }
            });
            assertTrue(done.await(10, TimeUnit.SECONDS), "托盘 owner 初始化超时");
            if (failure.get() != null) {
                throw new AssertionError("托盘 owner 初始化失败", failure.get());
            }
        } finally {
            runOnFx(Tray::dispose);
            runOnFx(() -> {
                if (owner.get() != null) {
                    owner.get().close();
                }
            });
            model.shutdown();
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

    private static void runOnFx(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS), "JavaFX 操作超时");
        if (failure.get() != null) {
            throw new AssertionError("JavaFX 操作失败", failure.get());
        }
    }
}
