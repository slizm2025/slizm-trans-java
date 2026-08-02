package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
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

    private static final String CARD_STYLE =
            "-fx-background-color: #1F2123; -fx-background-radius: 8;"
                    + " -fx-border-color: #3A3D42; -fx-border-radius: 8; -fx-border-width: 1;"
                    + " -fx-effect: dropshadow(three-pass-box, rgba(0,0,0,0.55), 12, 0, 0, 3);";
    private static final String ROW_IDLE =
            "-fx-text-fill: #C9CDD3; -fx-background-color: transparent; -fx-background-radius: 5;";
    private static final String ROW_HOVER =
            "-fx-text-fill: #1F2123; -fx-background-color: #F2C14E; -fx-background-radius: 5;";
    /** 透明 stage 四周为阴影预留的边距。 */
    private static final int SHADOW_MARGIN = 10;

    private static TrayIcon trayIcon;
    private static SystemTray systemTray;
    private static AppModel appModel;
    private static Runnable exitHandler = () -> Platform.exit();
    /**
     * 用真实 Stage 而不是 ContextMenu 承载菜单：
     * ContextMenu 必须挂在某个 Window 上，而之前用的隐藏锚点窗口（opacity=0、位于屏幕外、toBack）
     * 拿不到焦点，导致托盘点击的后续鼠标事件立刻触发 autoHide，菜单一闪而过、点不中"退出"。
     * 独立 Stage 可以正常获得焦点，行为与系统菜单一致。
     */
    private static Stage menuStage;
    /** 菜单会抢走前台焦点，所以在弹出之前就记下来源窗口，供"翻译当前选区"使用。 */
    private static volatile long pendingSourceWindow;

    private Tray() {
    }

    public static void init(AppModel model, Runnable onExit) {
        appModel = Objects.requireNonNull(model, "appModel");
        if (onExit != null) {
            exitHandler = onExit;
        }
        if (!SystemTray.isSupported()) {
            log.warn("当前系统不支持 SystemTray");
            return;
        }

        try {
            systemTray = SystemTray.getSystemTray();

            // 故意不传 PopupMenu：Windows 在 TrayIcon 关联了 PopupMenu 时会自己弹出原生菜单，
            // 而原生菜单在不同系统字体/代码页下会把中文渲染成方块。这里改为由 JavaFX 接管右键。
            trayIcon = new TrayIcon(createIcon(), "SlizmTrans");
            trayIcon.setImageAutoSize(true);
            trayIcon.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseReleased(MouseEvent e) {
                    if (e.isPopupTrigger()) {
                        openMenu(e.getXOnScreen(), e.getYOnScreen());
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (e.isPopupTrigger()) {
                        openMenu(e.getXOnScreen(), e.getYOnScreen());
                    }
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2 && e.getButton() == MouseEvent.BUTTON1) {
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
        Stage stage = menuStage;
        if (stage != null) {
            Platform.runLater(stage::hide);
        }
    }

    private static void openMenu(int screenX, int screenY) {
        // 必须在菜单抢走焦点之前取前台窗口，否则读到的会是菜单自己。
        long sourceWindow = 0L;
        try {
            sourceWindow = appModel.captureForegroundWindow();
        } catch (Exception e) {
            log.debug("记录来源窗口失败: {}", e.toString());
        }
        pendingSourceWindow = sourceWindow;
        Platform.runLater(() -> showMenuAt(screenX, screenY));
    }

    private static void showMenuAt(int screenX, int screenY) {
        try {
            ensureMenuStage();
            if (menuStage.isShowing()) {
                menuStage.hide();
                return;
            }

            // 未显示的 Stage 尺寸是 NaN，先以全透明显示拿到真实尺寸再定位。
            menuStage.setOpacity(0);
            menuStage.show();
            menuStage.sizeToScene();

            Rectangle2D bounds = Screen.getScreensForRectangle(screenX, screenY, 1, 1)
                    .stream()
                    .findFirst()
                    .orElse(Screen.getPrimary())
                    .getVisualBounds();
            double width = menuStage.getWidth();
            double height = menuStage.getHeight();
            // 托盘在屏幕右下角，菜单向左上展开，右下角贴住光标。
            double x = screenX - width + SHADOW_MARGIN;
            double y = screenY - height + SHADOW_MARGIN;
            x = Math.max(bounds.getMinX(), Math.min(x, bounds.getMaxX() - width));
            y = Math.max(bounds.getMinY(), Math.min(y, bounds.getMaxY() - height));
            menuStage.setX(x);
            menuStage.setY(y);
            menuStage.setOpacity(1);
            menuStage.toFront();
            menuStage.requestFocus();
        } catch (Exception e) {
            log.warn("弹出托盘菜单失败: {}", e.toString());
        }
    }

    private static void ensureMenuStage() {
        if (menuStage != null) {
            return;
        }

        menuStage = new Stage(StageStyle.TRANSPARENT);
        menuStage.setAlwaysOnTop(true);
        menuStage.setResizable(false);
        menuStage.setTitle("SlizmTrans");
        for (int size : new int[]{16, 24, 32, 48}) {
            URL url = Tray.class.getResource("/icons/app-" + size + ".png");
            if (url != null) {
                menuStage.getIcons().add(new javafx.scene.image.Image(url.toExternalForm()));
            }
        }

        VBox items = new VBox(1,
                menuRow("翻译当前选区", () -> appModel.translateSelection(pendingSourceWindow)),
                menuRow("打开设置", () -> appModel.showSettings()),
                divider(),
                menuRow("退出 SlizmTrans", () -> exitHandler.run()));
        items.setPadding(new Insets(6));
        items.setStyle(CARD_STYLE);
        items.setMinWidth(190);

        StackPane wrapper = new StackPane(items);
        wrapper.setPadding(new Insets(SHADOW_MARGIN));
        wrapper.setStyle("-fx-background-color: transparent;");

        Scene scene = new Scene(wrapper);
        scene.setFill(Color.TRANSPARENT);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                menuStage.hide();
            }
        });
        menuStage.setScene(scene);
        // 失焦即关闭，与系统菜单行为一致。
        menuStage.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused && menuStage.isShowing()) {
                menuStage.hide();
            }
        });
    }

    /**
     * 菜单项用 Label 而不是 MenuItem：由 JavaFX 文本引擎渲染中文，
     * 绕开 AWT 原生菜单在部分 Windows 字体配置下把汉字画成方块的问题。
     */
    private static Label menuRow(String text, Runnable action) {
        Label row = new Label(text);
        row.setFont(Font.font("Microsoft YaHei UI", 13));
        row.setMaxWidth(Double.MAX_VALUE);
        row.setPadding(new Insets(7, 12, 7, 12));
        row.setStyle(ROW_IDLE);
        row.setOnMouseEntered(e -> row.setStyle(ROW_HOVER));
        row.setOnMouseExited(e -> row.setStyle(ROW_IDLE));
        row.setOnMouseClicked(e -> {
            menuStage.hide();
            try {
                action.run();
            } catch (Exception ex) {
                log.warn("托盘菜单操作失败: {}", ex.toString());
            }
        });
        return row;
    }

    private static Region divider() {
        Region line = new Region();
        line.setMinHeight(1);
        line.setPrefHeight(1);
        line.setMaxHeight(1);
        line.setStyle("-fx-background-color: #33363A;");
        VBox.setMargin(line, new Insets(5, 8, 5, 8));
        return line;
    }

    /**
     * 托盘图标优先用打包好的多尺寸资源（深灰底 + 琥珀 ❯_ 提示符，与应用图标一致），
     * 系统按 DPI 自动挑选；资源缺失时按同一套视觉现画一个 16px 兜底。
     */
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
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new java.awt.Color(0x1F, 0x21, 0x23));
        g.fillRoundRect(0, 0, size, size, 5, 5);
        g.setColor(new java.awt.Color(0xF2, 0xC1, 0x4E));
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(5, 4, 8, 8);
        g.drawLine(8, 8, 5, 12);
        g.fillRect(9, 11, 4, 2);
        g.dispose();
        return image;
    }
}
