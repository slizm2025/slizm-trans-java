package com.slizm.trans.infrastructure.windows;

import com.slizm.trans.infrastructure.storage.SecretStores;
import com.slizm.trans.model.HotkeyConfiguration;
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

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<Thread> loopThread = new AtomicReference<>();
    private final AtomicReference<Long> threadId = new AtomicReference<>();
    private volatile Runnable callback;
    private volatile LongConsumer windowCallback;

    public synchronized boolean register(HotkeyConfiguration configuration, Runnable callback) {
        unregister();
        this.callback = callback;
        return registerInternal(configuration);
    }

    public synchronized boolean register(HotkeyConfiguration configuration, LongConsumer windowCallback) {
        unregister();
        this.windowCallback = windowCallback;
        return registerInternal(configuration);
    }

    private boolean registerInternal(HotkeyConfiguration configuration) {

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
            try {
                threadId.set((long) Kernel32.INSTANCE.GetCurrentThreadId());
                boolean ok = User32.INSTANCE.RegisterHotKey(
                        null,
                        HOTKEY_ID,
                        configuration.getModifiers(),
                        configuration.getVirtualKey());
                if (!ok) {
                    error.set("RegisterHotKey 失败，可能被其他程序占用: " + configuration.getDisplay());
                    synchronized (ready) {
                        ready.notifyAll();
                    }
                    return;
                }

                registered.set(true);
                running.set(true);
                synchronized (ready) {
                    ready.notifyAll();
                }

                WinUser.MSG msg = new WinUser.MSG();
                while (running.get()) {
                    int result = User32.INSTANCE.GetMessage(msg, null, 0, 0);
                    if (result <= 0) {
                        break;
                    }
                    if (msg.message == WM_HOTKEY && msg.wParam != null && msg.wParam.intValue() == HOTKEY_ID) {
                        LongConsumer windowAction = this.windowCallback;
                        Runnable action = this.callback;
                        try {
                            if (windowAction != null) {
                                WinDef.HWND foreground = User32.INSTANCE.GetForegroundWindow();
                                Pointer pointer = foreground == null ? null : foreground.getPointer();
                                windowAction.accept(pointer == null ? 0L : Pointer.nativeValue(pointer));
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
                    User32.INSTANCE.UnregisterHotKey(null, HOTKEY_ID);
                } catch (Exception ignored) {
                    // ignore
                }
                running.set(false);
                threadId.set(null);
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

        log.info("全局热键已注册: {}", configuration.getDisplay());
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

    @Override
    public void close() {
        unregister();
    }
}
