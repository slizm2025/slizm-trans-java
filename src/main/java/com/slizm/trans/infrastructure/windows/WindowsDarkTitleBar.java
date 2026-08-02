package com.slizm.trans.infrastructure.windows;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * 把原生窗口标题栏切换为 Windows 深色模式（DWM immersive dark mode）。
 *
 * <p>JavaFX 不提供标题栏配色 API，浅色标题栏配深色内容非常割裂。
 * 通过窗口标题找到 HWND 后设置 DWM 属性即可让系统绘制深色标题栏；
 * 非 Windows / 旧版本系统上静默跳过，属于纯装饰性增强，失败无副作用。
 */
public final class WindowsDarkTitleBar {
    private static final Logger log = LoggerFactory.getLogger(WindowsDarkTitleBar.class);

    /** Windows 10 2004+ / Windows 11 的正式属性值。 */
    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    /** Windows 10 1809~1909 使用的旧属性值。 */
    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19;

    private interface Dwmapi extends StdCallLibrary {
        Dwmapi INSTANCE = Native.load("dwmapi", Dwmapi.class);

        int DwmSetWindowAttribute(HWND hwnd, int attribute, IntByReference value, int size);
    }

    private WindowsDarkTitleBar() {
    }

    /** 按窗口标题查找并应用深色标题栏。需在窗口 show 之后调用（此前没有 HWND）。 */
    public static void apply(String windowTitle) {
        if (!isWindows() || windowTitle == null || windowTitle.isBlank()) {
            return;
        }
        try {
            HWND hwnd = User32.INSTANCE.FindWindow(null, windowTitle);
            if (hwnd == null) {
                log.debug("未找到窗口，跳过深色标题栏: {}", windowTitle);
                return;
            }
            IntByReference enabled = new IntByReference(1);
            int result = Dwmapi.INSTANCE.DwmSetWindowAttribute(
                    hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, enabled, 4);
            if (result != 0) {
                Dwmapi.INSTANCE.DwmSetWindowAttribute(
                        hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, enabled, 4);
            }
        } catch (Throwable t) {
            // 装饰性功能：任何失败（缺 dwmapi、旧系统）都只记日志
            log.debug("应用深色标题栏失败: {}", t.toString());
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
