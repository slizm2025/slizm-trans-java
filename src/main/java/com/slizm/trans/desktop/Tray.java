package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.stage.PopupWindow.AnchorLocation;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.AWTException;
import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.imageio.ImageIO;

public final class Tray {
    private static final Logger log = LoggerFactory.getLogger(Tray.class);

    private static final List<String> MENU_LABELS = List.of(
            "翻译当前选区", "打开设置", "退出 SlizmTrans");

    private static TrayIcon trayIcon;
    private static SystemTray systemTray;
    private static ContextMenu popupMenu;
    private static Stage popupOwnerStage;
    private static Window preferredOwnerWindow;
    private static AppModel appModel;
    private static Runnable exitHandler = () -> Platform.exit();

    // The popup takes focus, so capture the source window before it opens.
    private static volatile long pendingSourceWindow;
    private static boolean sourceWindowCapturedForClick;
    private static boolean popupRequestedForClick;

    private Tray() {
    }

    public static void init(AppModel model, Runnable onExit) {
        init(model, onExit, null);
    }

    public static void init(AppModel model, Runnable onExit, Window ownerWindow) {
        appModel = Objects.requireNonNull(model, "appModel");
        preferredOwnerWindow = ownerWindow;
        if (onExit != null) {
            exitHandler = onExit;
        }
        if (!SystemTray.isSupported()) {
            log.warn("当前系统不支持 SystemTray");
            return;
        }

        try {
            systemTray = SystemTray.getSystemTray();
            popupMenu = createPopupMenu();
            preparePopupOwner();
            trayIcon = new TrayIcon(createIcon(), "SlizmTrans");
            trayIcon.setImageAutoSize(true);
            trayIcon.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    if (!isSecondaryClick(event)) {
                        return;
                    }
                    rememberSourceWindow();
                    sourceWindowCapturedForClick = true;
                    if (!popupRequestedForClick) {
                        popupRequestedForClick = true;
                        openMenu(event.getXOnScreen(), event.getYOnScreen());
                    }
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (!isSecondaryClick(event)) {
                        return;
                    }
                    if (!sourceWindowCapturedForClick) {
                        rememberSourceWindow();
                    }
                    if (!popupRequestedForClick) {
                        popupRequestedForClick = true;
                        openMenu(event.getXOnScreen(), event.getYOnScreen());
                    }
                    sourceWindowCapturedForClick = false;
                    popupRequestedForClick = false;
                }

                @Override
                public void mouseClicked(MouseEvent event) {
                    if (event.getClickCount() == 2 && event.getButton() == MouseEvent.BUTTON1) {
                        Platform.runLater(appModel::showSettings);
                    }
                }
            });
            systemTray.add(trayIcon);
        } catch (AWTException e) {
            log.error("初始化托盘失败: {}", e.getMessage());
        }
    }

    public static void dispose() {
        if (systemTray != null && trayIcon != null) {
            systemTray.remove(trayIcon);
        }
        trayIcon = null;
        sourceWindowCapturedForClick = false;
        popupRequestedForClick = false;

        Runnable hidePopup = () -> {
            if (popupMenu != null) {
                popupMenu.hide();
            }
            if (popupOwnerStage != null) {
                popupOwnerStage.hide();
            }
            popupMenu = null;
            popupOwnerStage = null;
            preferredOwnerWindow = null;
        };
        if (Platform.isFxApplicationThread()) {
            hidePopup.run();
        } else {
            try {
                Platform.runLater(hidePopup);
            } catch (IllegalStateException e) {
                log.debug("JavaFX 已退出，跳过托盘弹窗清理: {}", e.toString());
            }
        }
        appModel = null;
        systemTray = null;
        exitHandler = Platform::exit;
    }

    static boolean isSecondaryClick(MouseEvent event) {
        return event != null
                && (event.isPopupTrigger() || event.getButton() == MouseEvent.BUTTON3);
    }

    static List<String> menuLabels() {
        return MENU_LABELS;
    }

    static Point2D popupPosition(double pointerX,
                                 double pointerY,
                                 double popupWidth,
                                 double popupHeight,
                                 Rectangle2D visualBounds) {
        double maxX = Math.max(visualBounds.getMinX(), visualBounds.getMaxX() - popupWidth);
        double maxY = Math.max(visualBounds.getMinY(), visualBounds.getMaxY() - popupHeight);
        double x = clamp(pointerX - popupWidth, visualBounds.getMinX(), maxX);
        double y = clamp(pointerY - popupHeight, visualBounds.getMinY(), maxY);
        return new Point2D(x, y);
    }

    private static void rememberSourceWindow() {
        try {
            pendingSourceWindow = appModel.captureForegroundWindow();
        } catch (Exception e) {
            log.debug("记录来源窗口失败: {}", e.toString());
        }
    }

    private static void openMenu(int screenX, int screenY) {
        try {
            Platform.runLater(() -> showMenuAt(screenX, screenY));
        } catch (IllegalStateException e) {
            log.debug("JavaFX 已退出，跳过托盘菜单显示: {}", e.toString());
        }
    }

    private static void showMenuAt(int screenX, int screenY) {
        try {
            if (popupMenu == null) {
                popupMenu = createPopupMenu();
            }
            if (popupMenu.isShowing()) {
                popupMenu.hide();
                return;
            }
            Window owner = ensurePopupOwner(screenX, screenY);
            if (owner == null) {
                return;
            }
            // ContextMenu cannot apply a bottom-right anchor correctly until its
            // skin has been laid out. Show it once, then relocate it using its real size.
            popupMenu.setAnchorLocation(AnchorLocation.WINDOW_TOP_LEFT);
            popupMenu.show(owner, screenX, screenY);
            positionPopup(screenX, screenY);
        } catch (Exception e) {
            log.warn("弹出托盘菜单失败: {}", e.toString());
        }
    }

    /**
     * JavaFX needs a native owner window before ContextMenu.show can create its popup.
     * Keep the transparent utility stage on a real screen so JavaFX initializes the
     * correct output scale even when the settings stage has never been shown.
     */
    private static void preparePopupOwner() {
        Rectangle2D bounds = Screen.getPrimary().getVisualBounds();
        Runnable prepare = () -> ensurePopupOwner(bounds.getMinX(), bounds.getMinY());
        if (Platform.isFxApplicationThread()) {
            prepare.run();
            return;
        }
        try {
            Platform.runLater(prepare);
        } catch (IllegalStateException e) {
            log.debug("JavaFX 尚未启动，延迟准备托盘弹窗 owner: {}", e.toString());
        }
    }

    private static void positionPopup(int screenX, int screenY) {
        Screen screen = screenAt(screenX, screenY);
        Point2D position = popupPosition(
                screenX,
                screenY,
                popupMenu.getWidth(),
                popupMenu.getHeight(),
                screen.getVisualBounds());
        popupMenu.setX(position.getX());
        popupMenu.setY(position.getY());
    }

    private static ContextMenu createPopupMenu() {
        ContextMenu menu = new ContextMenu();

        MenuItem translate = new MenuItem(MENU_LABELS.get(0));
        translate.setOnAction(event -> {
            long sourceWindow = pendingSourceWindow;
            appModel.translateSelection(sourceWindow);
        });

        MenuItem settings = new MenuItem(MENU_LABELS.get(1));
        settings.setOnAction(event -> appModel.showSettings());

        MenuItem exit = new MenuItem(MENU_LABELS.get(2));
        exit.setOnAction(event -> exitHandler.run());

        menu.getItems().setAll(translate, settings, new SeparatorMenuItem(), exit);
        menu.setAutoHide(true);
        return menu;
    }

    private static Window ensurePopupOwner(double screenX, double screenY) {
        if (preferredOwnerWindow != null && preferredOwnerWindow.isShowing()) {
            return preferredOwnerWindow;
        }
        try {
            if (popupOwnerStage == null) {
                popupOwnerStage = new Stage(StageStyle.UTILITY);
                popupOwnerStage.setOpacity(0);
                popupOwnerStage.setResizable(false);
                popupOwnerStage.setWidth(1);
                popupOwnerStage.setHeight(1);
            }
            Rectangle2D visualBounds = screenAt(screenX, screenY).getVisualBounds();
            popupOwnerStage.setX(visualBounds.getMinX());
            popupOwnerStage.setY(visualBounds.getMinY());
            if (!popupOwnerStage.isShowing()) {
                popupOwnerStage.show();
            }
            return popupOwnerStage;
        } catch (RuntimeException e) {
            log.warn("创建托盘菜单 owner 失败: {}", e.toString());
            return null;
        }
    }

    private static Screen screenAt(double screenX, double screenY) {
        List<Screen> screens = Screen.getScreensForRectangle(screenX, screenY, 1, 1);
        return screens.isEmpty() ? Screen.getPrimary() : screens.get(0);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(value, max));
    }

    private static Image createIcon() {
        List<Image> variants = new ArrayList<>();
        for (int size : new int[]{16, 24, 32, 48}) {
            URL url = Tray.class.getResource("/icons/app-" + size + ".png");
            if (url != null) {
                try {
                    variants.add(ImageIO.read(url));
                } catch (IOException e) {
                    log.debug("读取托盘图标资源失败 {}: {}", url, e.toString());
                }
            }
        }
        if (!variants.isEmpty()) {
            return variants.size() == 1
                    ? variants.get(0)
                    : new BaseMultiResolutionImage(variants.toArray(new Image[0]));
        }
        return drawFallbackIcon();
    }

    private static Image drawFallbackIcon() {
        int size = 16;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setColor(new java.awt.Color(0x1F, 0x21, 0x23));
        graphics.fillRoundRect(0, 0, size, size, 5, 5);
        graphics.setColor(new java.awt.Color(0xF2, 0xC1, 0x4E));
        graphics.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.drawLine(5, 4, 8, 8);
        graphics.drawLine(8, 8, 5, 12);
        graphics.fillRect(9, 11, 4, 2);
        graphics.dispose();
        return image;
    }
}
