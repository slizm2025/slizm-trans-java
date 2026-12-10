using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;

namespace SlizmTrans.Native.UiaSelection;

internal static class ClipboardSelection
{
    private const uint CfText = 1;
    private const uint CfOemText = 7;
    private const uint CfDib = 8;
    private const uint CfUnicodeText = 13;
    private const uint CfHdrop = 15;
    private const uint CfLocale = 16;
    private const uint CfDibV5 = 17;
    private const uint GmemMoveable = 0x0002;
    private const uint KeyeventfKeyup = 0x0002;
    private const uint InputKeyboard = 1;
    private const ushort VkMenu = 0x12;
    private const ushort VkControl = 0x11;
    private const ushort VkShift = 0x10;
    private const ushort VkLwin = 0x5B;
    private const ushort VkRwin = 0x5C;
    private const ushort VkC = 0x43;
    private const int PollMilliseconds = 5;
    private const int ForegroundTimeoutMilliseconds = 500;
    private const int ModifierTimeoutMilliseconds = 1500;
    // Ctrl+C 后 800ms 内剪贴板仍未更新基本不会再成功；过长的等待只是拖慢响应。
    private const int TimeoutMilliseconds = 800;

    // 快照/还原覆盖的格式集合。字节级原样回放，不需要理解各格式内部结构。
    // 注册格式（HTML/PNG）在首次使用时解析；CF_BITMAP(2) 是 GDI 句柄格式，
    // 无法用 GlobalAlloc 字节块还原，存在此类格式时不得模拟复制。
    private static readonly uint[] SnapshotFormats = InitSnapshotFormats();

    private static uint[] InitSnapshotFormats()
    {
        var formats = new List<uint> { CfText, CfOemText, CfUnicodeText, CfLocale, CfDib, CfDibV5, CfHdrop };
        AddRegisteredFormat(formats, "Rich Text Format");
        AddRegisteredFormat(formats, "HTML Format");
        AddRegisteredFormat(formats, "PNG");
        return formats.ToArray();
    }

    private static void AddRegisteredFormat(List<uint> formats, string name)
    {
        var format = RegisterClipboardFormat(name);
        if (format != 0)
        {
            formats.Add(format);
        }
    }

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

        if (!WaitForHotkeyModifiersRelease())
        {
            error = "快捷键修饰键仍处于按下状态";
            return null;
        }

        if (!TryEnsureForeground(targetHwnd))
        {
            error = "无法恢复源窗口焦点";
            return null;
        }

        GetWindowThreadProcessId(targetHwnd, out var targetPid);
        var snapshot = TrySnapshotClipboard(out var sequence);
        if (targetPid == 0 || snapshot == null || sequence == 0)
        {
            error = "无法确认源窗口或备份剪贴板";
            return null;
        }

        var owner = CreateWindowExW(0, "STATIC", "", 0, 0, 0, 0, 0, new IntPtr(-3), IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
        if (owner == IntPtr.Zero)
        {
            error = "无法创建剪贴板所有者窗口";
            return null;
        }

        try
        {
            return CopyAndRead(targetHwnd, targetPid, owner, sequence, snapshot, out error);
        }
        finally
        {
            DestroyWindow(owner);
        }
    }

    private static string? CopyAndRead(IntPtr targetHwnd, uint targetPid, IntPtr owner, uint sequence,
        List<KeyValuePair<uint, byte[]>> snapshot, out string? error)
    {
        error = null;
        var terminalShortcut = IsTerminalWindow(targetHwnd);
        if (GetForegroundWindow() != targetHwnd || GetClipboardSequenceNumber() != sequence)
        {
            error = "复制前源窗口或剪贴板已变化";
            return null;
        }
        if (!SendCopyShortcut(terminalShortcut))
        {
            error = "无法注入复制快捷键";
            return null;
        }

        var deadline = Environment.TickCount64 + TimeoutMilliseconds;

        while (Environment.TickCount64 < deadline)
        {
            if (GetClipboardSequenceNumber() != sequence && OpenClipboard(owner))
            {
                try
                {
                    // Validate the writer, read and restore under one clipboard lock.
                    GetWindowThreadProcessId(GetClipboardOwner(), out var writerPid);
                    if (writerPid != targetPid || GetClipboardSequenceNumber() == sequence)
                    {
                        error = "无法确认剪贴板内容来自源窗口";
                        return null;
                    }
                    var text = ReadOpenClipboardText();
                    if (!RestoreOpenClipboard(snapshot))
                    {
                        error = "未能完整还原剪贴板";
                        return null;
                    }
                    if (string.IsNullOrWhiteSpace(text))
                    {
                        error = "剪贴板不包含选中文本";
                        return null;
                    }
                    return text;
                }
                finally
                {
                    CloseClipboard();
                }
            }
            Thread.Sleep(PollMilliseconds);
        }

        error = "复制快捷键未产生新的文本";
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

    /// <summary>
    /// 对快照格式集合内的剪贴板内容做字节级快照。要求剪贴板未被打开（内部自开自关）。
    /// 返回 null 表示无法完整备份；仅当剪贴板确实为空时才返回空列表。
    /// </summary>
    private static List<KeyValuePair<uint, byte[]>>? TrySnapshotClipboard(out uint sequence)
    {
        sequence = 0;
        if (!OpenClipboard(IntPtr.Zero))
        {
            return null;
        }

        try
        {
            var entries = CaptureFormats(EnumerateOpenFormats(), SnapshotFormats, format => {
                var handle = GetClipboardData(format);
                return handle == IntPtr.Zero ? null : ReadGlobalBytes(handle);
            });

            sequence = GetClipboardSequenceNumber();
            return entries;
        }
        finally
        {
            CloseClipboard();
        }
    }

    private static IEnumerable<uint> EnumerateOpenFormats()
    {
        uint format = 0;
        while ((format = EnumClipboardFormats(format)) != 0)
            yield return format;
        int error = Marshal.GetLastPInvokeError();
        if (error != 0) throw new Win32Exception(error);
    }

    internal static List<KeyValuePair<uint, byte[]>>? CaptureFormats(IEnumerable<uint> formats,
        uint[] supported, Func<uint, byte[]?> read)
    {
        var entries = new List<KeyValuePair<uint, byte[]>>();
        foreach (var format in formats)
        {
            if (!supported.Contains(format) || read(format) is not { Length: > 0 } bytes)
                return null;
            entries.Add(new(format, bytes));
        }
        return entries;
    }

    private static bool RestoreOpenClipboard(List<KeyValuePair<uint, byte[]>> entries)
    {
        // Allocate before emptying: an allocation failure must leave the clipboard intact.
        var buffers = new IntPtr[entries.Count];
        try
        {
            for (var i = 0; i < entries.Count; i++)
            {
                var bytes = entries[i].Value;
                buffers[i] = GlobalAlloc(GmemMoveable, (UIntPtr)bytes.Length);
                if (buffers[i] == IntPtr.Zero) return false;
                var ptr = GlobalLock(buffers[i]);
                if (ptr == IntPtr.Zero) return false;
                try { Marshal.Copy(bytes, 0, ptr, bytes.Length); }
                finally { GlobalUnlock(buffers[i]); }
            }
            if (!EmptyClipboard()) return false;
            var restored = true;
            for (var i = 0; i < entries.Count; i++)
            {
                if (SetClipboardData(entries[i].Key, buffers[i]) != IntPtr.Zero)
                    buffers[i] = IntPtr.Zero; // Ownership transferred to Windows.
                else
                    restored = false;
            }
            return restored;
        }
        finally
        {
            foreach (var handle in buffers)
                if (handle != IntPtr.Zero) GlobalFree(handle);
        }
    }

    private static byte[]? ReadGlobalBytes(IntPtr handle)
    {
        var pointer = GlobalLock(handle);
        if (pointer == IntPtr.Zero)
        {
            return null;
        }

        try
        {
            var size = GlobalSize(handle);
            if (size == 0)
            {
                return null;
            }

            var bytes = new byte[size];
            Marshal.Copy(pointer, bytes, 0, bytes.Length);
            return bytes;
        }
        finally
        {
            GlobalUnlock(handle);
        }
    }

    private static string? ReadOpenClipboardText()
    {
        if (IsClipboardFormatAvailable(CfUnicodeText))
            return ReadGlobalString(GetClipboardData(CfUnicodeText), Encoding.Unicode);
        return IsClipboardFormatAvailable(CfText)
            ? ReadGlobalString(GetClipboardData(CfText), Encoding.Default) : null;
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

    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern IntPtr CreateWindowExW(uint exStyle, string className, string name, uint style,
        int x, int y, int width, int height, IntPtr parent, IntPtr menu, IntPtr instance, IntPtr param);

    [DllImport("user32.dll")]
    private static extern bool DestroyWindow(IntPtr hwnd);

    [DllImport("user32.dll")]
    private static extern IntPtr GetClipboardOwner();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint GetClipboardSequenceNumber();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool EmptyClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetClipboardData(uint format, IntPtr hMem);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint RegisterClipboardFormat(string lpszFormat);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint EnumClipboardFormats(uint format);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalFree(IntPtr hMem);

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

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern UIntPtr GlobalSize(IntPtr hMem);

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
