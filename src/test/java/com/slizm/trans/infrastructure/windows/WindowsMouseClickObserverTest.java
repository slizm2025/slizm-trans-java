package com.slizm.trans.infrastructure.windows;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

class WindowsMouseClickObserverTest {

    @Test
    void stopIsSafeWhenObserverWasNeverStarted() {
        WindowsMouseClickObserver observer = new WindowsMouseClickObserver();
        assertDoesNotThrow(observer::stop);
        assertDoesNotThrow(observer::close);
        assertFalse(observer.isRunning());
    }
}
