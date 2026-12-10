package com.slizm.trans.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DoubleAltGestureTest {
    private final DoubleAltGesture gesture = new DoubleAltGesture();

    private boolean event(int key, boolean down, long millis, long window, boolean blocked) {
        return gesture.accept(key, down, TimeUnit.MILLISECONDS.toNanos(millis), window, blocked);
    }

    private boolean tap(int key, long millis, long window) {
        assertFalse(event(key, true, millis, window, false));
        return event(key, false, millis + 30, window, false);
    }

    @ParameterizedTest
    @ValueSource(ints = {0x12, 0xA4, 0xA5})
    void firesOnlyOnSecondReleaseAndCanRepeat(int alt) {
        assertFalse(tap(alt, 0, 1));
        assertTrue(tap(alt, 150, 1));
        assertFalse(event(alt, false, 190, 1, false));
        assertFalse(tap(alt, 250, 1));
        assertTrue(tap(alt, 400, 1));
    }

    @Test
    void acceptsExactTimingLimit() {
        assertFalse(event(0xA4, true, 0, 1, false));
        assertFalse(event(0xA4, false, 400, 1, false));
        assertFalse(event(0xA4, true, 401, 1, false));
        assertTrue(event(0xA4, false, 800, 1, false));
    }

    @Test
    void expiresAndRecoversWithNextPair() {
        assertFalse(tap(0xA4, 0, 1));
        assertFalse(tap(0xA4, 500, 1));
        assertTrue(tap(0xA4, 650, 1));
    }

    @Test
    void rejectsLongHoldAndAutoRepeat() {
        assertFalse(event(0xA4, true, 0, 1, false));
        assertFalse(event(0xA4, false, 401, 1, false));
        assertFalse(tap(0xA4, 450, 1));
        assertFalse(event(0xA4, true, 550, 1, false));
        assertFalse(event(0xA4, true, 560, 1, false));
        assertFalse(event(0xA4, false, 580, 1, false));
        assertFalse(tap(0xA4, 650, 1));
        assertTrue(tap(0xA4, 750, 1));
    }

    @Test
    void requiresSameAltAndWindow() {
        assertFalse(tap(0xA4, 0, 1));
        assertFalse(tap(0xA5, 100, 1));
        assertFalse(tap(0xA5, 200, 2));
        assertTrue(tap(0xA5, 300, 2));
    }

    @Test
    void rejectsWindowChangeDuringTapAndMissingForeground() {
        assertFalse(tap(0xA4, 0, 1));
        assertFalse(event(0xA4, true, 100, 1, false));
        assertFalse(event(0xA4, false, 130, 2, false));
        assertFalse(tap(0xA4, 200, 2));
        assertFalse(tap(0xA4, 250, 0));
        assertFalse(tap(0xA4, 300, 2));
    }

    @Test
    void interveningKeysBreakPairAndChordsRejectTap() {
        assertFalse(tap(0xA4, 0, 1));
        assertFalse(event(0x44, true, 60, 1, false));
        assertFalse(event(0x44, false, 70, 1, false));
        assertFalse(tap(0xA4, 100, 1));
        assertFalse(event(0xA4, true, 200, 1, false));
        assertFalse(event(0x09, true, 210, 1, false));
        assertFalse(event(0x09, false, 220, 1, false));
        assertFalse(event(0xA4, false, 230, 1, false));
        assertFalse(tap(0xA4, 300, 1));
        assertTrue(tap(0xA4, 400, 1));
    }

    @Test
    void blockedEventsAndResetBreakPair() {
        assertFalse(tap(0xA4, 0, 1));
        assertFalse(event(0xA4, true, 100, 1, true));
        assertFalse(event(0xA4, false, 130, 1, false));
        assertFalse(tap(0xA4, 200, 1));
        gesture.reset();
        assertFalse(tap(0xA4, 300, 1));
        assertTrue(tap(0xA4, 400, 1));
    }

    @Test
    void overlappingAltKeysDoNotFormPair() {
        assertFalse(event(0xA4, true, 0, 1, false));
        assertFalse(event(0xA5, true, 10, 1, false));
        assertFalse(event(0xA4, false, 20, 1, false));
        assertFalse(event(0xA5, false, 30, 1, false));
        assertFalse(tap(0xA4, 100, 1));
        assertTrue(tap(0xA4, 200, 1));
    }
}
