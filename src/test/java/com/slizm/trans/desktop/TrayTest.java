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
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.layout.Pane;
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
        assertEquals(List.of("翻译当前选区", "打开设置", "清空译文缓存", "退出 SlizmTrans"), Tray.menuLabels());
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
    void awtCoordinatesAreScaledDownToJfxLogicalSpaceOnHidpi() {
        // 125% 缩放：AWT 上报物理像素，JavaFX 使用逻辑坐标
        java.awt.Dimension awt = new java.awt.Dimension(2560, 1440);
        Rectangle2D jfx = new Rectangle2D(0, 0, 2048, 1152);

        double scale = Tray.awtToJfxScale(awt, jfx);
        assertEquals(0.8, scale, 1e-9);
        assertEquals(new Point2D(2000, 1120), Tray.applyAwtScale(2500, 1400, scale));
    }

    @Test
    void awtScaleIsIdentityWhenToolkitsAgree() {
        assertEquals(1.0, Tray.awtToJfxScale(
                new java.awt.Dimension(1920, 1080),
                new Rectangle2D(0, 0, 1920, 1080)), 1e-9);
    }

    @Test
    void awtScaleFallsBackToIdentityForDegenerateInput() {
        assertEquals(1.0, Tray.awtToJfxScale(null, null), 1e-9);
        assertEquals(1.0, Tray.awtToJfxScale(new java.awt.Dimension(0, 0),
                new Rectangle2D(0, 0, 1920, 1080)), 1e-9);
        assertEquals(1.0, Tray.awtToJfxScale(new java.awt.Dimension(1920, 1080),
                new Rectangle2D(0, 0, 0, 0)), 1e-9);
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
        AtomicReference<Stage> owner = new AtomicReference<>();
        AtomicReference<ContextMenu> popup = new AtomicReference<>();
        Rectangle2D visualBounds = Screen.getPrimary().getVisualBounds();
        int screenX = (int) visualBounds.getMaxX() - 8;
        int screenY = (int) visualBounds.getMaxY() - 8;
        try {
            runOnFx(() -> {
                try {
                    Stage settingsOwner = new Stage();
                    settingsOwner.setScene(new Scene(new Pane(), 320, 240));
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

                    popup.set(showTrayMenu(screenX, screenY));
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });

            awaitFxPulse();
            runOnFx(() -> assertMenuContentsVisible(popup.get(), visualBounds));
            for (int state = 0; state < 3; state++) {
                int ownerState = state;
                runOnFx(() -> {
                    popup.get().hide();
                    if (ownerState == 1) {
                        owner.get().show();
                    } else if (ownerState == 2) {
                        owner.get().hide();
                    }
                    popup.set(showTrayMenu(screenX, screenY));
                    assertEquals(ownerState == 1, owner.get().isShowing());
                });
                awaitFxPulse();
                runOnFx(() -> assertMenuContentsVisible(popup.get(), visualBounds));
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

    private static ContextMenu showTrayMenu(int screenX, int screenY) {
        try {
            Method showMenuAt = Tray.class.getDeclaredMethod("showMenuAt", int.class, int.class);
            showMenuAt.setAccessible(true);
            Field menuField = Tray.class.getDeclaredField("popupMenu");
            menuField.setAccessible(true);
            ContextMenu menu = (ContextMenu) menuField.get(null);
            // Desktop focus changes must not hide the popup before layout assertions.
            menu.setAutoHide(false);
            showMenuAt.invoke(null, screenX, screenY);
            return menu;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void assertMenuContentsVisible(ContextMenu menu, Rectangle2D visualBounds) {
        assertTrue(menu != null && menu.isShowing(), "Tray menu must be showing");
        // Native popup dimensions can round up by one device pixel on scaled displays.
        double pixelX = 1 / Screen.getPrimary().getOutputScaleX();
        double pixelY = 1 / Screen.getPrimary().getOutputScaleY();
        assertTrue(menu.getX() >= visualBounds.getMinX() - pixelX
                        && menu.getY() >= visualBounds.getMinY() - pixelY
                        && menu.getX() + menu.getWidth() <= visualBounds.getMaxX() + pixelX
                        && menu.getY() + menu.getHeight() <= visualBounds.getMaxY() + pixelY,
                "Tray menu must fit inside " + visualBounds + ": x=" + menu.getX()
                        + ", y=" + menu.getY() + ", width=" + menu.getWidth()
                        + ", height=" + menu.getHeight());

        Node root = menu.getScene().getRoot();
        Bounds contentBounds = root.localToScene(root.getLayoutBounds());
        assertTrue(contentBounds.getHeight() > 0, "Tray menu content must not collapse to zero height");
        var items = root.lookupAll(".menu-item");
        assertEquals(Tray.menuLabels().size(), items.size());
        for (Node item : items) {
            Bounds bounds = item.localToScene(item.getLayoutBounds());
            assertTrue(item.isVisible() && bounds.getWidth() > 0 && bounds.getHeight() > 0,
                    "Each tray menu item must have visible content");
            assertTrue(bounds.getMinX() >= contentBounds.getMinX() - 0.01
                            && bounds.getMaxX() <= contentBounds.getMaxX() + 0.01
                            && bounds.getMinY() >= contentBounds.getMinY() - 0.01
                            && bounds.getMaxY() <= contentBounds.getMaxY() + 0.01,
                    "Tray menu items must not be clipped into a scrolling strip");
        }
    }

    private static void awaitFxPulse() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        runOnFx(() -> new AnimationTimer() {
            private boolean firstPulse = true;

            @Override
            public void handle(long now) {
                if (firstPulse) {
                    firstPulse = false;
                    return;
                }
                stop();
                done.countDown();
            }
        }.start());
        assertTrue(done.await(10, TimeUnit.SECONDS), "JavaFX layout pulse timed out");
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
