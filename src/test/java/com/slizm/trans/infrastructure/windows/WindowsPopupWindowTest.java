package com.slizm.trans.infrastructure.windows;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class WindowsPopupWindowTest {

    @Test
    void noTaskbarConfigurationIsSafeOutsideWindowsOrWithoutWindow() {
        assertDoesNotThrow(() -> WindowsPopupWindow.applyNoTaskbar(""));
        assertDoesNotThrow(() -> WindowsPopupWindow.applyNoTaskbar("missing-window-title"));
        assertDoesNotThrow(() -> WindowsPopupWindow.containsPoint("", 0, 0));
    }
}
