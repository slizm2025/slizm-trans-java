package com.slizm.trans.infrastructure.windows;

import com.slizm.trans.infrastructure.storage.SecretStores;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;

/**
 * 从窗口句柄解析窗口类名（策略学习的主键）。
 * 独立于侧车：策略决策发生在读取**之前**，必须能从 HWND 直接拿到键。
 * 任何失败返回 null（按默认策略处理），绝不抛出。
 */
public final class WindowClassResolver {

    public String resolve(long hwnd) {
        if (hwnd <= 0 || !SecretStores.isWindows()) {
            return null;
        }
        try {
            char[] buffer = new char[256];
            int length = User32.INSTANCE.GetClassName(new WinDef.HWND(new Pointer(hwnd)), buffer, buffer.length);
            if (length <= 0) {
                return null;
            }
            String name = new String(buffer, 0, length);
            return name.isBlank() ? null : name;
        } catch (Exception e) {
            return null;
        }
    }
}
