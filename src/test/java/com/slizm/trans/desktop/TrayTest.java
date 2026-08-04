package com.slizm.trans.desktop;

import org.junit.jupiter.api.Test;
import javafx.stage.PopupWindow.AnchorLocation;

import java.awt.Canvas;
import java.awt.event.MouseEvent;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrayTest {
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
    void trayPopupUsesPointerAsBottomRightAnchor() {
        assertEquals(AnchorLocation.WINDOW_BOTTOM_RIGHT, Tray.popupAnchorLocation());
    }
}
