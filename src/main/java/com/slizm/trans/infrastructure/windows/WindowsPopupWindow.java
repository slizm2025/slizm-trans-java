package com.slizm.trans.infrastructure.windows;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/** Windows 辅助窗口样式：不创建任务栏按钮，也不请求任务栏注意力。 */
public final class WindowsPopupWindow {
    private static final Logger log = LoggerFactory.getLogger(WindowsPopupWindow.class);

    private static final int GWL_EXSTYLE = -20;
    private static final long WS_EX_TOOLWINDOW = 0x00000080L;
    private static final long WS_EX_APPWINDOW = 0x00040000L;
    private static final int SWP_NOSIZE = 0x0001;
    private static final int SWP_NOMOVE = 0x0002;
    private static final int SWP_NOZORDER = 0x0004;
    private static final int SWP_FRAMECHANGED = 0x0020;

    private WindowsPopupWindow() {
    }

    /**
     * 对已经创建的 HWND 进行防御性样式校正。面板本身在 show() 前已通过
     * JavaFX owner 关系成为辅助窗口，因此这里不会承担首次任务栏身份切换。
     */
    public static void applyNoTaskbar(String windowTitle) {
        if (!isWindows() || windowTitle == null || windowTitle.isBlank()) {
            return;
        }
        try {
            HWND hwnd = User32.INSTANCE.FindWindow(null, windowTitle);
            if (hwnd == null) {
                log.debug("未找到翻译面板窗口，跳过任务栏样式: {}", windowTitle);
                return;
            }
            LONG_PTR current = User32.INSTANCE.GetWindowLongPtr(hwnd, GWL_EXSTYLE);
            long style = current.longValue();
            style = (style & ~WS_EX_APPWINDOW) | WS_EX_TOOLWINDOW;
            User32.INSTANCE.SetWindowLongPtr(hwnd, GWL_EXSTYLE, new Pointer(style));
            User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_FRAMECHANGED);
        } catch (Throwable t) {
            log.debug("设置翻译面板任务栏样式失败: {}", t.toString());
        }
    }

    /**
     * Tests a low-level mouse-hook point against the native window rectangle.
     * Both values are in the Windows desktop coordinate space, so this avoids
     * mixing JavaFX logical coordinates with physical DPI-scaled hook points.
     */
    public static boolean containsPoint(String windowTitle, int screenX, int screenY) {
        if (!isWindows() || windowTitle == null || windowTitle.isBlank()) {
            return false;
        }
        try {
            HWND hwnd = User32.INSTANCE.FindWindow(null, windowTitle);
            if (hwnd == null) {
                return false;
            }
            RECT rect = new RECT();
            if (!User32.INSTANCE.GetWindowRect(hwnd, rect)) {
                return false;
            }
            return screenX >= rect.left && screenX < rect.right
                    && screenY >= rect.top && screenY < rect.bottom;
        } catch (Throwable t) {
            log.debug("检查窗口命中区域失败: {}", t.toString());
            return false;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
