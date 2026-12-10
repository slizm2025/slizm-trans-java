package com.slizm.trans.infrastructure.windows;

import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.model.HotkeyConfiguration;
import com.sun.jna.platform.win32.User32;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GlobalHotkeyServiceTest {
    @Test
    void combinationStaysRegisteredWhileDoubleAltIsToggledAndIsReleasedOnClose() {
        assumeTrue(SecretStores.isWindows());
        HotkeyConfiguration combination = HotkeyConfiguration.parse("CTRL+SHIFT+F23");
        int probeId = 0x534C5A55;
        boolean probeRegistered = User32.INSTANCE.RegisterHotKey(null, probeId,
                combination.getModifiers(), combination.getVirtualKey());
        assumeTrue(probeRegistered, "Test combination already in use");
        User32.INSTANCE.UnregisterHotKey(null, probeId);
        GlobalHotkeyService service = new GlobalHotkeyService();
        try {
            for (boolean doubleAlt : new boolean[] {true, false, true}) {
                assertTrue(service.register(combination, doubleAlt, hwnd -> {}));
                assertTrue(service.isRunning());
                probeRegistered = User32.INSTANCE.RegisterHotKey(null, probeId,
                        combination.getModifiers(), combination.getVirtualKey());
                assertFalse(probeRegistered, "Combination must remain active alongside double Alt");
            }
            service.close();
            probeRegistered = User32.INSTANCE.RegisterHotKey(null, probeId,
                    combination.getModifiers(), combination.getVirtualKey());
            assertTrue(probeRegistered, "Closing must release the combination as well as the hook");
        } finally {
            service.close();
            if (probeRegistered) {
                User32.INSTANCE.UnregisterHotKey(null, probeId);
            }
        }
    }

    @Test
    void failedCombinedRegistrationCanRecoverAfterConflictIsRemoved() {
        assumeTrue(SecretStores.isWindows());
        HotkeyConfiguration combination = HotkeyConfiguration.parse("CTRL+SHIFT+F24");
        int probeId = 0x534C5A56;
        boolean probeRegistered = User32.INSTANCE.RegisterHotKey(null, probeId,
                combination.getModifiers(), combination.getVirtualKey());
        assumeTrue(probeRegistered, "Test combination already in use");
        GlobalHotkeyService service = new GlobalHotkeyService();
        try {
            assertThrows(IllegalStateException.class,
                    () -> service.register(combination, true, hwnd -> {}));
            assertFalse(service.isRunning());
            User32.INSTANCE.UnregisterHotKey(null, probeId);
            probeRegistered = false;
            assertTrue(service.register(combination, true, hwnd -> {}));
            assertTrue(service.isRunning());
        } finally {
            service.close();
            if (probeRegistered) {
                User32.INSTANCE.UnregisterHotKey(null, probeId);
            }
        }
    }

    @Test
    void doubleAltHookCanBeRegisteredReplacedAndClosed() {
        assumeTrue(SecretStores.isWindows());
        GlobalHotkeyService service = new GlobalHotkeyService();
        try {
            assertTrue(service.register(HotkeyConfiguration.parse("ALT+ALT"), () -> {}));
            assertTrue(service.isRunning());
            assertTrue(service.register(HotkeyConfiguration.parse("ALT+ALT"), () -> {}));
            assertTrue(service.isRunning());
            service.unregister();
            assertFalse(service.isRunning());
            assertTrue(service.register(HotkeyConfiguration.parse("ALT+ALT"), () -> {}));
        } finally {
            service.close();
        }
        assertFalse(service.isRunning());
    }
}
