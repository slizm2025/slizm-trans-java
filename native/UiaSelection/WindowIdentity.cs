using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace SlizmTrans.Native.UiaSelection;

/// <summary>
/// 读取目标窗口的窗口类名与所属进程名，随选区结果一并返回。
/// 宿主用这两个字段做"按窗口类记忆取词策略"，任何失败都返回 null——
/// 身份信息只是学习依据，绝不能让它拖垮选区读取本身。
/// </summary>
internal static class WindowIdentity
{
    private const uint ProcessQueryLimitedInformation = 0x1000;

    public static (string? WindowClass, string? ProcessName) Describe(IntPtr hwnd)
    {
        return (TryGetWindowClass(hwnd), TryGetProcessName(hwnd));
    }

    private static string? TryGetWindowClass(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero)
        {
            return null;
        }

        try
        {
            var className = new StringBuilder(256);
            var length = GetClassName(hwnd, className, className.Capacity);
            var value = length > 0 ? className.ToString(0, length) : string.Empty;
            return string.IsNullOrWhiteSpace(value) ? null : value;
        }
        catch (Exception)
        {
            return null;
        }
    }

    private static string? TryGetProcessName(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero)
        {
            return null;
        }

        try
        {
            if (GetWindowThreadProcessId(hwnd, out var processId) == 0 || processId == 0)
            {
                return null;
            }

            var handle = OpenProcess(ProcessQueryLimitedInformation, false, processId);
            if (handle == IntPtr.Zero)
            {
                return null;
            }

            try
            {
                // 先按 MAX_PATH 试一次；路径超长时用返回的实际大小扩容重试。
                const uint initialCapacity = 260u;
                var capacity = initialCapacity;
                var buffer = new StringBuilder((int)capacity);
                if (!QueryFullProcessImageName(handle, 0, buffer, ref capacity))
                {
                    if (capacity <= initialCapacity)
                    {
                        return null;
                    }

                    buffer = new StringBuilder((int)capacity);
                    if (!QueryFullProcessImageName(handle, 0, buffer, ref capacity))
                    {
                        return null;
                    }
                }

                var fullPath = buffer.ToString();
                if (string.IsNullOrWhiteSpace(fullPath))
                {
                    return null;
                }

                var fileName = Path.GetFileName(fullPath.TrimEnd('\0'));
                return string.IsNullOrWhiteSpace(fileName) ? null : fileName;
            }
            finally
            {
                CloseHandle(handle);
            }
        }
        catch (Exception)
        {
            return null;
        }
    }

    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint dwDesiredAccess, bool bInheritHandle, uint dwProcessId);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool QueryFullProcessImageName(
        IntPtr hProcess, uint dwFlags, StringBuilder lpExeName, ref uint lpdwSize);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr hObject);
}
