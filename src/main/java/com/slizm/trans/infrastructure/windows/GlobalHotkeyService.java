package com.slizm.trans.infrastructure.windows;

import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.DoubleAltGesture;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

public class GlobalHotkeyService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(GlobalHotkeyService.class);
    private static final int HOTKEY_ID = 0x534C5A54; // SLZT
    private static final int WM_HOTKEY = 0x0312;
    private static final int WM_QUIT = 0x0012;
    private static final int WM_DOUBLE_ALT = 0x8001;
    private volatile WinUser.LowLevelKeyboardProc keyboardCallback;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<Thread> loopThread = new AtomicReference<>();
    private final AtomicReference<Long> threadId = new AtomicReference<>();
    private volatile Runnable callback;
    private volatile LongConsumer windowCallback;

    public synchronized boolean register(HotkeyConfiguration configuration, Runnable callback) {
        unregister();
        this.callback = callback;
        return registerInternal(configuration, false);
    }

    public synchronized boolean register(HotkeyConfiguration configuration, LongConsumer windowCallback) {
        return register(configuration, false, windowCallback);
    }

    public synchronized boolean register(HotkeyConfiguration configuration, boolean doubleAltEnabled,
                                         LongConsumer windowCallback) {
        unregister();
        this.windowCallback = windowCallback;
        return registerInternal(configuration, doubleAltEnabled);
    }

    private boolean registerInternal(HotkeyConfiguration configuration, boolean doubleAltEnabled) {

        if (!SecretStores.isWindows()) {
            log.info("当前平台不支持全局热键注册: {}", System.getProperty("os.name"));
            return false;
        }
        if (configuration == null) {
            throw new IllegalArgumentException("热键配置不能为空");
        }

        AtomicBoolean registered = new AtomicBoolean(false);
        AtomicReference<String> error = new AtomicReference<>();
        Object ready = new Object();

        Thread thread = new Thread(() -> {
            WinUser.HHOOK hook = null;
            boolean combinationRegistered = false;
            try {
                threadId.set((long) Kernel32.INSTANCE.GetCurrentThreadId());
                User32.INSTANCE.PeekMessage(new WinUser.MSG(), null, 0, 0, 0);
                if (!configuration.isDoubleAlt()) {
                    combinationRegistered = User32.INSTANCE.RegisterHotKey(
                            null, HOTKEY_ID, configuration.getModifiers(), configuration.getVirtualKey());
                    if (!combinationRegistered) {
                        throw new IllegalStateException("全局热键注册失败: " + configuration.getDisplay());
                    }
                }
                if (doubleAltEnabled || configuration.isDoubleAlt()) {
                    DoubleAltGesture gesture = new DoubleAltGesture();
                    int messageThread = Kernel32.INSTANCE.GetCurrentThreadId();
                    keyboardCallback = (code, wParam, info) -> {
                        if (code >= 0 && info != null && wParam != null) {
                            int message = wParam.intValue();
                            if (message == 0x100 || message == 0x104 || message == 0x101 || message == 0x105) {
                                boolean down = message == 0x100 || message == 0x104;
                                boolean alt = info.vkCode == 0x12 || info.vkCode == 0xA4 || info.vkCode == 0xA5;
                                boolean blocked = (info.flags & 0x12) != 0 || (alt && otherModifierPressed(info.vkCode));
                                long sourceWindow = alt ? foregroundWindow() : 0L;
                                if (gesture.accept(info.vkCode, down, System.nanoTime(), sourceWindow, blocked)) {
                                    // Keep UI work outside the low-level hook and preserve the captured source.
                                    User32.INSTANCE.PostThreadMessage(messageThread, WM_DOUBLE_ALT,
                                            new WinDef.WPARAM(0), new WinDef.LPARAM(sourceWindow));
                                }
                            }
                        }
                        return User32.INSTANCE.CallNextHookEx(null, code, wParam,
                                new WinDef.LPARAM(info == null ? 0 : Pointer.nativeValue(info.getPointer())));
                    };
                    hook = User32.INSTANCE.SetWindowsHookEx(13, keyboardCallback, null, 0);
                    if (hook == null) {
                        throw new IllegalStateException("双击 Alt 注册失败");
                    }
                }

                running.set(true);
                registered.set(true);
                synchronized (ready) {
                    ready.notifyAll();
                }

                WinUser.MSG msg = new WinUser.MSG();
                while (running.get()) {
                    int result = User32.INSTANCE.GetMessage(msg, null, 0, 0);
                    if (result <= 0) {
                        break;
                    }
                    if (msg.message == WM_DOUBLE_ALT || (msg.message == WM_HOTKEY
                            && msg.wParam != null && msg.wParam.intValue() == HOTKEY_ID)) {
                        LongConsumer windowAction = this.windowCallback;
                        Runnable action = this.callback;
                        try {
                            if (windowAction != null) {
                                windowAction.accept(msg.message == WM_DOUBLE_ALT
                                        ? msg.lParam.longValue() : foregroundWindow());
                            } else if (action != null) {
                                action.run();
                            }
                        } catch (Exception e) {
                            log.warn("热键回调失败: {}", e.toString());
                        }
                    } else if (msg.message == WM_QUIT) {
                        break;
                    }
                }
            } catch (UnsatisfiedLinkError e) {
                error.set("JNA 无法加载 Windows User32: " + e.getMessage());
                synchronized (ready) {
                    ready.notifyAll();
                }
            } catch (Exception e) {
                error.set(e.getMessage());
                synchronized (ready) {
                    ready.notifyAll();
                }
            } finally {
                try {
                    if (hook != null) {
                        User32.INSTANCE.UnhookWindowsHookEx(hook);
                    }
                } catch (Exception ignored) {
                    // ignore
                } finally {
                    if (combinationRegistered) {
                        try {
                            User32.INSTANCE.UnregisterHotKey(null, HOTKEY_ID);
                        } catch (Exception ignored) {
                            // Release each native registration independently.
                        }
                    }
                }
                running.set(false);
                threadId.set(null);
                keyboardCallback = null;
            }
        }, "slizm-global-hotkey");
        thread.setDaemon(true);
        loopThread.set(thread);
        thread.start();

        synchronized (ready) {
            long deadline = System.currentTimeMillis() + 3000;
            while (!registered.get() && error.get() == null && System.currentTimeMillis() < deadline) {
                try {
                    ready.wait(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        if (!registered.get()) {
            String message = error.get() == null ? "热键注册超时" : error.get();
            log.warn(message);
            unregister();
            throw new IllegalStateException(message);
        }

        log.info("全局热键已注册: {}, doubleAlt={}", configuration.getDisplay(),
                doubleAltEnabled || configuration.isDoubleAlt());
        return true;
    }

    public synchronized void unregister() {
        running.set(false);
        callback = null;
        windowCallback = null;
        Long id = threadId.get();
        if (id != null) {
            try {
                User32.INSTANCE.PostThreadMessage(id.intValue(), WM_QUIT, new WinDef.WPARAM(0), new WinDef.LPARAM(0));
            } catch (Exception e) {
                log.debug("发送退出消息失败: {}", e.toString());
            }
        }
        Thread thread = loopThread.getAndSet(null);
        if (thread != null) {
            try {
                thread.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (SecretStores.isWindows()) {
            try {
                User32.INSTANCE.UnregisterHotKey(null, HOTKEY_ID);
            } catch (Exception ignored) {
                // ignore
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    private static long foregroundWindow() {
        WinDef.HWND foreground = User32.INSTANCE.GetForegroundWindow();
        Pointer pointer = foreground == null ? null : foreground.getPointer();
        return pointer == null ? 0L : Pointer.nativeValue(pointer);
    }

    private static boolean otherModifierPressed(int altKey) {
        for (int key : new int[] {0x10, 0x11, 0x5B, 0x5C}) {
            if ((User32.INSTANCE.GetAsyncKeyState(key) & 0x8000) != 0) {
                return true;
            }
        }
        int oppositeAlt = altKey == 0xA4 ? 0xA5 : altKey == 0xA5 ? 0xA4 : 0;
        if (oppositeAlt != 0 && (User32.INSTANCE.GetAsyncKeyState(oppositeAlt) & 0x8000) != 0) {
            return true;
        }
        return false;
    }

    @Override
    public void close() {
        unregister();
    }
}
