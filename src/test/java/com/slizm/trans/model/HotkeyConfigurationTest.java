package com.slizm.trans.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotkeyConfigurationTest {
    @Test
    void parsesDoubleAltWithoutChangingCombinationHotkeys() {
        for (String value : new String[] {"ALT+ALT", "alt + alt", " Alt+Alt "}) {
            HotkeyConfiguration config = HotkeyConfiguration.parse(value);
            assertTrue(config.isDoubleAlt());
            assertEquals("ALT+ALT", config.getDisplay());
        }
        org.junit.jupiter.api.Assertions.assertFalse(HotkeyConfiguration.parse("ALT+D").isDoubleAlt());
        assertThrows(IllegalArgumentException.class, () -> HotkeyConfiguration.parse("ALT"));
        assertThrows(IllegalArgumentException.class, () -> HotkeyConfiguration.parse("CTRL+CTRL"));
    }

    @Test
    void parsesAltD() {
        HotkeyConfiguration config = HotkeyConfiguration.parse("ALT+D");
        assertEquals(0x0001, config.getModifiers());
        assertEquals('D', config.getVirtualKey());
        assertEquals("ALT+D", config.getDisplay());
    }

    @Test
    void parsesCtrlShiftF2() {
        HotkeyConfiguration config = HotkeyConfiguration.parse("ctrl + shift + f2");
        assertEquals(0x0002 | 0x0004, config.getModifiers());
        assertEquals(0x71, config.getVirtualKey());
        assertTrue(config.getDisplay().contains("CTRL"));
        assertTrue(config.getDisplay().contains("SHIFT"));
        assertTrue(config.getDisplay().contains("F2"));
    }

    @Test
    void rejectsPrimaryOnly() {
        assertThrows(IllegalArgumentException.class, () -> HotkeyConfiguration.parse("D"));
    }
}
