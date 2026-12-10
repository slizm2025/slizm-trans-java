package com.slizm.trans.model;

import java.util.concurrent.TimeUnit;

/** Recognizes two standalone taps without consuming or synthesizing keyboard input. */
public final class DoubleAltGesture {
    private static final long LIMIT = TimeUnit.MILLISECONDS.toNanos(400);
    private int heldAlt;
    private long pressedAt;
    private long pressedWindow;
    private long firstRelease;
    private long firstWindow;
    private int firstAlt;
    private boolean rejected;

    public boolean accept(int key, boolean down, long now, long window, boolean blocked) {
        boolean alt = key == 0x12 || key == 0xA4 || key == 0xA5;
        if (blocked || !alt || window == 0) {
            firstAlt = 0;
            if (alt && !down) {
                reset();
            } else if (heldAlt != 0 || alt) {
                if (heldAlt == 0) heldAlt = key;
                rejected = true;
            }
            return false;
        }
        if (down) {
            if (heldAlt != 0) {
                // Auto-repeat or overlapping left/right Alt is not a tap.
                firstAlt = 0;
                rejected = true;
                return false;
            }
            heldAlt = key;
            pressedAt = now;
            pressedWindow = window;
            return false;
        }
        if (rejected || heldAlt != key || pressedWindow != window || now - pressedAt > LIMIT) {
            reset();
            return false;
        }
        heldAlt = 0;
        if (firstAlt == key && firstWindow == window && now - firstRelease <= LIMIT) {
            reset();
            return true;
        }
        firstAlt = key;
        firstWindow = window;
        firstRelease = now;
        return false;
    }

    public void reset() {
        heldAlt = 0;
        firstAlt = 0;
        rejected = false;
    }
}
