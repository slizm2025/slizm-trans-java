package com.slizm.trans.desktop;

import com.slizm.trans.AppModel;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.Objects;

public final class Tray {
    private static final Logger log = LoggerFactory.getLogger(Tray.class);

    private static TrayIcon trayIcon;
    private static SystemTray systemTray;
    private static AppModel appModel;
    private static Runnable exitHandler = () -> Platform.exit();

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
            PopupMenu popup = new PopupMenu();
            popup.add(createMenuItem("翻译当前选区", e -> appModel.translateSelection()));
            popup.add(createMenuItem("打开设置", e -> Platform.runLater(appModel::showSettings)));
            popup.addSeparator();
            popup.add(createMenuItem("退出", e -> exitHandler.run()));

            trayIcon = new TrayIcon(createIcon(), "SlizmTrans", popup);
            trayIcon.setImageAutoSize(true);
            trayIcon.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2) {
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
    }

    private static MenuItem createMenuItem(String text, java.awt.event.ActionListener listener) {
        MenuItem item = new MenuItem(text);
        item.addActionListener(listener);
        return item;
    }

    private static Image createIcon() {
        int size = 16;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(42, 110, 246));
        g.fillRoundRect(0, 0, size, size, 6, 6);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        g.drawString("S", 4, 12);
        g.dispose();
        return image;
    }
}