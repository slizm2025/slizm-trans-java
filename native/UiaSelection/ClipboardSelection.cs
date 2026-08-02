using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;

namespace SlizmTrans.Native.UiaSelection;

internal static class ClipboardSelection
{
    private const uint CfText = 1;
    private const uint CfUnicodeText = 13;
    private const uint KeyeventfKeyup = 0x0002;
    private const uint InputKeyboard = 1;
    private const ushort VkMenu = 0x12;
    private const ushort VkControl = 0x11;
    private const ushort VkShift = 0x10;
    private const ushort VkLwin = 0x5B;
    private const ushort VkRwin = 0x5C;
    private const ushort VkC = 0x43;
    private const int PollMilliseconds = 25;
    private const int ForegroundTimeoutMilliseconds = 500;
    private const int ModifierTimeoutMilliseconds = 300;
    private const int TimeoutMilliseconds = 1800;

    public static string? TryRead(IntPtr sourceHwnd, out string? error)
    {
        error = null;
        if (!OperatingSystem.IsWindows())
        {
            error = "仅支持 Windows 剪贴板";
            return null;
        }

        var targetHwnd = sourceHwnd == IntPtr.Zero ? GetForegroundWindow() : sourceHwnd;
        if (targetHwnd == IntPtr.Zero)
        {
            error = "未找到源窗口";
            return null;
        }

        if (!TryEnsureForeground(targetHwnd))
        {
            error = "无法恢复源窗口焦点";
            return null;
        }

        if (!WaitForHotkeyModifiersRelease())
        {
            error = "快捷键修饰键仍处于按下状态";
            return null;
        }

        // Take the snapshot only after the target has focus, so unrelated clipboard updates
        // during activation are not mistaken for the copy operation.
        var sequence = GetClipboardSequenceNumber();
        if (sequence == 0)
        {
            error = "无法读取剪贴板序列号";
            return null;
        }

        var terminalShortcut = IsTerminalWindow(targetHwnd);
        if (!SendCopyShortcut(terminalShortcut))
        {
            error = "无法注入复制快捷键";
            return null;
        }

        var deadline = Environment.TickCount64 + TimeoutMilliseconds;
        string? clipboardError = null;
        while (Environment.TickCount64 < deadline)
        {
            if (GetClipboardSequenceNumber() != sequence)
            {
                if (TryReadClipboardText(out var text, out var readError)
                    && !string.IsNullOrWhiteSpace(text))
                {
                    return text;
                }

                clipboardError = readError;
            }

            Thread.Sleep(PollMilliseconds);
        }

        error = string.IsNullOrWhiteSpace(clipboardError)
            ? "复制快捷键未产生新的文本"
            : $"复制快捷键未产生文本（{clipboardError}）";
        return null;
    }

    private static bool TryEnsureForeground(IntPtr targetHwnd)
    {
        if (GetForegroundWindow() == targetHwnd)
        {
            return true;
        }

        SetForegroundWindow(targetHwnd);
        var deadline = Environment.TickCount64 + ForegroundTimeoutMilliseconds;
        while (Environment.TickCount64 < deadline)
        {
            if (GetForegroundWindow() == targetHwnd)
            {
                return true;
            }

            Thread.Sleep(PollMilliseconds);
        }

        return false;
    }

    private static bool WaitForHotkeyModifiersRelease()
    {
        var deadline = Environment.TickCount64 + ModifierTimeoutMilliseconds;
        while (Environment.TickCount64 < deadline)
        {
            if (!IsKeyDown(VkMenu)
                && !IsKeyDown(VkControl)
                && !IsKeyDown(VkShift)
                && !IsKeyDown(VkLwin)
                && !IsKeyDown(VkRwin))
            {
                return true;
            }

            Thread.Sleep(PollMilliseconds);
        }

        return false;
    }

    private static bool IsKeyDown(ushort virtualKey)
    {
        return (GetAsyncKeyState(virtualKey) & 0x8000) != 0;
    }

    private static bool SendCopyShortcut(bool terminalShortcut)
    {
        var inputs = terminalShortcut
            ? new[]
            {
                KeyDown(VkControl),
                KeyDown(VkShift),
                KeyDown(VkC),
                KeyUp(VkC),
                KeyUp(VkShift),
                KeyUp(VkControl)
            }
            : new[]
            {
                KeyDown(VkControl),
                KeyDown(VkC),
                KeyUp(VkC),
                KeyUp(VkControl)
            };

        return SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>()) == inputs.Length;
    }

    private static INPUT KeyDown(ushort key) => new()
    {
        Type = InputKeyboard,
        Data = new INPUTUNION
        {
            Keyboard = new KEYBDINPUT { Vk = key }
        }
    };

    private static INPUT KeyUp(ushort key) => new()
    {
        Type = InputKeyboard,
        Data = new INPUTUNION
        {
            Keyboard = new KEYBDINPUT { Vk = key, Flags = KeyeventfKeyup }
        }
    };

    private static bool TryReadClipboardText(out string? text, out string? error)
    {
        text = null;
        error = null;
        if (!OpenClipboard(IntPtr.Zero))
        {
            error = new Win32Exception(Marshal.GetLastWin32Error()).Message;
            return false;
        }

        try
        {
            if (IsClipboardFormatAvailable(CfUnicodeText))
            {
                text = ReadGlobalString(GetClipboardData(CfUnicodeText), Encoding.Unicode);
            }

            if (string.IsNullOrWhiteSpace(text) && IsClipboardFormatAvailable(CfText))
            {
                text = ReadGlobalString(GetClipboardData(CfText), Encoding.Default);
            }

            if (string.IsNullOrWhiteSpace(text))
            {
                error = "剪贴板不包含文本格式";
                return false;
            }

            return true;
        }
        finally
        {
            CloseClipboard();
        }
    }

    private static string? ReadGlobalString(IntPtr handle, Encoding encoding)
    {
        if (handle == IntPtr.Zero)
        {
            return null;
        }

        var pointer = GlobalLock(handle);
        if (pointer == IntPtr.Zero)
        {
            return null;
        }

        try
        {
            if (encoding == Encoding.Unicode)
            {
                return Marshal.PtrToStringUni(pointer);
            }

            var bytes = new List<byte>();
            for (var offset = 0; offset < 1_000_000; offset++)
            {
                var value = Marshal.ReadByte(pointer, offset);
                if (value == 0)
                {
                    break;
                }

                bytes.Add(value);
            }

            return encoding.GetString(bytes.ToArray());
        }
        finally
        {
            GlobalUnlock(handle);
        }
    }

    private static bool IsTerminalWindow(IntPtr hwnd)
    {
        var className = new StringBuilder(256);
        GetClassName(hwnd, className, className.Capacity);
        var value = className.ToString();
        return value.Contains("CASCADIA", StringComparison.OrdinalIgnoreCase)
               || value.Contains("CONSOLE", StringComparison.OrdinalIgnoreCase)
               || value.Contains("TERMINAL", StringComparison.OrdinalIgnoreCase);
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint GetClipboardSequenceNumber();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool IsClipboardFormatAvailable(uint format);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetClipboardData(uint format);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GlobalUnlock(IntPtr hMem);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern short GetAsyncKeyState(ushort virtualKey);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint Type;
        public INPUTUNION Data;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct INPUTUNION
    {
        [FieldOffset(0)]
        public MOUSEINPUT Mouse;

        [FieldOffset(0)]
        public KEYBDINPUT Keyboard;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int Dx;
        public int Dy;
        public uint MouseData;
        public uint Flags;
        public uint Time;
        public IntPtr ExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort Vk;
        public ushort Scan;
        public uint Flags;
        public uint Time;
        public IntPtr ExtraInfo;
    }
}
