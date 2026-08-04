package com.slizm.trans.infrastructure.windows;

import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Observes primary mouse presses on the Windows desktop while a popup is visible.
 * The hook is scoped to the popup lifetime and is a no-op on other platforms.
 */
public final class WindowsMouseClickObserver implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WindowsMouseClickObserver.class);

    private static final int WH_MOUSE_LL = 14;
    private static final int WM_LBUTTONDOWN = 0x0201;
    private static final int WM_QUIT = 0x0012;
    private static final int PM_NOREMOVE = 0x0000;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean installed = new AtomicBoolean(false);
    private final AtomicReference<Thread> loopThread = new AtomicReference<>();
    private final AtomicReference<Long> threadId = new AtomicReference<>();
    private volatile BiConsumer<Integer, Integer> clickHandler;
    /** Strong reference required while the native hook is installed. */
    private volatile WinUser.LowLevelMouseProc callback;
    private volatile WinUser.HHOOK hook;

    public synchronized boolean start(BiConsumer<Integer, Integer> handler) {
        stop();
        if (!isWindows() || handler == null) {
            return false;
        }

        clickHandler = handler;
        AtomicReference<String> error = new AtomicReference<>();
        Object ready = new Object();
        Thread thread = new Thread(() -> runHookLoop(ready, error), "slizm-mouse-click-observer");
        thread.setDaemon(true);
        loopThread.set(thread);
        thread.start();

        synchronized (ready) {
            long deadline = System.currentTimeMillis() + 3000;
            while (!installed.get() && error.get() == null && System.currentTimeMillis() < deadline) {
                try {
                    ready.wait(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        if (!installed.get()) {
            String message = error.get() == null ? "Windows 鼠标监听注册超时" : error.get();
            log.debug(message);
            stop();
            return false;
        }
        return true;
    }

    private void runHookLoop(Object ready, AtomicReference<String> error) {
        try {
            threadId.set((long) Kernel32.INSTANCE.GetCurrentThreadId());
            // Create the thread message queue before installing the hook so stop() can wake GetMessage.
            User32.INSTANCE.PeekMessage(new WinUser.MSG(), null, 0, 0, PM_NOREMOVE);
            callback = (code, wParam, info) -> {
                if (code >= 0 && wParam != null && wParam.intValue() == WM_LBUTTONDOWN && info != null) {
                    WinDef.POINT point = info.pt;
                    BiConsumer<Integer, Integer> handler = clickHandler;
                    if (point != null && handler != null) {
                        try {
                            handler.accept(point.x, point.y);
                        } catch (Throwable t) {
                            log.debug("Windows 鼠标点击回调失败: {}", t.toString());
                        }
                    }
                }
                return User32.INSTANCE.CallNextHookEx(hook, code, wParam,
                        info == null ? new WinDef.LPARAM(0) : new WinDef.LPARAM(
                                com.sun.jna.Pointer.nativeValue(info.getPointer())));
            };
            // For a WH_MOUSE_LL hook installed by this process, hMod must be null
            // when the thread id is zero; the callback is kept alive above.
            hook = User32.INSTANCE.SetWindowsHookEx(WH_MOUSE_LL, callback, null, 0);
            if (hook == null) {
                error.set("SetWindowsHookEx(WH_MOUSE_LL) 失败");
                synchronized (ready) {
                    ready.notifyAll();
                }
                return;
            }

            running.set(true);
            installed.set(true);
            synchronized (ready) {
                ready.notifyAll();
            }

            WinUser.MSG message = new WinUser.MSG();
            while (running.get()) {
                int result = User32.INSTANCE.GetMessage(message, null, 0, 0);
                if (result <= 0 || message.message == WM_QUIT) {
                    break;
                }
                User32.INSTANCE.TranslateMessage(message);
                User32.INSTANCE.DispatchMessage(message);
            }
        } catch (Throwable t) {
            error.set(t.getMessage() == null ? t.toString() : t.getMessage());
            synchronized (ready) {
                ready.notifyAll();
            }
            log.debug("Windows 鼠标监听失败: {}", t.toString());
        } finally {
            WinUser.HHOOK currentHook = hook;
            hook = null;
            if (currentHook != null) {
                try {
                    User32.INSTANCE.UnhookWindowsHookEx(currentHook);
                } catch (Throwable ignored) {
                    // ignore cleanup failures
                }
            }
            callback = null;
            installed.set(false);
            running.set(false);
            threadId.set(null);
        }
    }

    public synchronized void stop() {
        running.set(false);
        clickHandler = null;

        WinUser.HHOOK currentHook = hook;
        if (currentHook != null) {
            try {
                User32.INSTANCE.UnhookWindowsHookEx(currentHook);
            } catch (Throwable e) {
                log.debug("解除 Windows 鼠标监听失败: {}", e.toString());
            }
        }

        Long id = threadId.get();
        if (id != null) {
            try {
                User32.INSTANCE.PostThreadMessage(id.intValue(), WM_QUIT,
                        new WinDef.WPARAM(0), new WinDef.LPARAM(0));
            } catch (Throwable e) {
                log.debug("发送鼠标监听退出消息失败: {}", e.toString());
            }
        }

        Thread thread = loopThread.getAndSet(null);
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        callback = null;
        hook = null;
        installed.set(false);
    }

    public boolean isRunning() {
        return running.get() && installed.get();
    }

    @Override
    public void close() {
        stop();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
