using System.Globalization;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Windows.Automation;
using System.Windows.Automation.Text;

namespace SlizmTrans.Native.UiaSelection;

internal static class Program
{
    private const int MaxTextLength = 8000;
    private const int MaxAncestorDepth = 16;
    // 1024 个跨进程 COM 调用的最坏情况要几百毫秒；128 已覆盖真实文本控件分布，
    // 且命中带选区的文本控件后会立即停止遍历。
    private const int MaxDescendantCandidates = 128;

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            try
            {
                Console.OutputEncoding = Encoding.UTF8;
            }
            catch (IOException)
            {
                // Some hosts do not expose a console; inherited pipe handles still support protocol output.
            }

            if (IsDaemonMode(args))
            {
                return RunDaemon();
            }

            var options = ParseOptions(args);
            bool readOnly = HasFlag(args, "--uia-text-only");
            // Bound the child's lifetime even when the host cancels and kills the parent.
            using var watchdog = readOnly ? new Timer(_ => Environment.Exit(3), null, 2400, Timeout.Infinite) : null;
            var result = readOnly
                ? ReadTextOnly(options.SourceHwnd)
                : ReadSelection(options.SourceHwnd, options.AllowClipboardFallback, options.ClipboardOnly);
            Console.Out.Write(JsonSerializer.Serialize(result));
            return result.Status.Equals("success", StringComparison.OrdinalIgnoreCase) ? 0 : 2;
        }
        catch (Exception ex)
        {
            var failure = new SelectionPayload("error", "", false, FormatException(ex), "none", null, null);
            Console.Out.Write(JsonSerializer.Serialize(failure));
            return 1;
        }
    }

    private static bool IsDaemonMode(string[] args)
    {
        foreach (var argument in args)
        {
            if (argument.Equals("--daemon", StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }

        return false;
    }

    /// <summary>
    /// 常驻模式：stdin 每行一个请求（{"hwnd":123,"fallback":true,"clipboardOnly":false}），
    /// stdout 每行一个 JSON 响应。fallback/clipboardOnly 可省略，省略时保持旧行为。
    /// 进程启动（约 1.2 秒的 .NET 运行时开销）只发生一次，由宿主在应用启动阶段预热。
    /// stdin 关闭（宿主退出）时 ReadLine 返回 null，本进程随之退出，不留孤儿进程。
    /// </summary>
    private static int RunDaemon()
    {
        try
        {
            Console.InputEncoding = Encoding.UTF8;
        }
        catch (IOException)
        {
            // 无控制台的宿主下管道句柄仍然可用。
        }

        using var stdout = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false))
        {
            AutoFlush = true
        };

        // 把 UIA COM 初始化（实测 150-180ms）挪到就绪信号之前，
        // 之后每次读选区只剩真正的探测与复制成本。
        WarmUpUiAutomation();

        stdout.WriteLine(JsonSerializer.Serialize(
            new SelectionPayload("ready", "", false, null, "none", null, null)));

        string? line;
        while ((line = Console.In.ReadLine()) is not null)
        {
            if (string.IsNullOrWhiteSpace(line))
            {
                continue;
            }

            SelectionPayload payload;
            try
            {
                var request = ParseDaemonRequest(line);
                payload = ReadSelection(request.SourceHwnd, request.AllowClipboardFallback, request.ClipboardOnly);
            }
            catch (Exception ex)
            {
                // 单个请求失败不终止守护进程：响应错误行后继续服务下一个请求。
                payload = new SelectionPayload("error", "", false, FormatException(ex), "none", null, null);
            }

            stdout.WriteLine(JsonSerializer.Serialize(payload));
        }

        return 0;
    }

    private static void WarmUpUiAutomation()
    {
        try
        {
            var focused = AutomationElement.FocusedElement;
            try
            {
                _ = TreeWalker.ControlViewWalker.GetParent(focused);
            }
            catch (Exception)
            {
                // 预热失败不影响后续按需初始化。
            }
        }
        catch (Exception)
        {
            // 无前台窗口等场景下预热失败可以接受。
        }
    }

    private readonly record struct DaemonRequest(
        IntPtr SourceHwnd,
        bool AllowClipboardFallback,
        bool ClipboardOnly);

    private static DaemonRequest ParseDaemonRequest(string line)
    {
        try
        {
            using var document = JsonDocument.Parse(line);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                return new DaemonRequest(IntPtr.Zero, false, false);
            }

            var hwnd = IntPtr.Zero;
            if (root.TryGetProperty("hwnd", out var hwndProperty)
                && hwndProperty.ValueKind == JsonValueKind.Number
                && hwndProperty.TryGetInt64(out var hwndValue)
                && hwndValue > 0)
            {
                hwnd = new IntPtr(hwndValue);
            }

            return new DaemonRequest(
                hwnd,
                GetBooleanProperty(root, "fallback"),
                GetBooleanProperty(root, "clipboardOnly"));
        }
        catch (JsonException)
        {
            // 非法请求按无窗口处理。
            return new DaemonRequest(IntPtr.Zero, false, false);
        }
    }

    private static bool GetBooleanProperty(JsonElement root, string name)
    {
        return root.TryGetProperty(name, out var property)
               && property.ValueKind == JsonValueKind.True;
    }

    private readonly record struct ReadOptions(IntPtr SourceHwnd, bool AllowClipboardFallback, bool ClipboardOnly);

    private static ReadOptions ParseOptions(string[] args)
    {
        var hwnd = ParseSourceHwnd(args);
        var fallback = HasFlag(args, "--fallback");
        var clipboardOnly = HasFlag(args, "--clipboard-only");
        return new ReadOptions(hwnd, fallback, clipboardOnly);
    }

    private static bool HasFlag(string[] args, string flag)
    {
        foreach (var argument in args)
        {
            if (argument.Equals(flag, StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }

        return false;
    }

    private static SelectionPayload ReadSelection(IntPtr sourceHwnd, bool allowClipboardFallback, bool clipboardOnly)
    {
        var (windowClass, processName) = WindowIdentity.Describe(sourceHwnd);

        if (!clipboardOnly)
        {
            bool detected;
            try
            {
                detected = HasAnyUiaSelection(sourceHwnd);
            }
            catch (Exception ex)
            {
                // UIA candidate enumeration threw before we could even probe for a selection.
                // No clipboard attempt: without a UIA selection gate we risk copying the wrong content.
                return new SelectionPayload(
                    "error", "", false,
                    $"UIA 选区枚举失败（{FormatException(ex)}）",
                    "none", windowClass, processName);
            }

            if (detected)
            {
                return ReadViaClipboard("uia", sourceHwnd, windowClass, processName);
            }

            // Without a UIA selection gate, only send Ctrl+C when the host explicitly opted in
            // (learned clipboard-first strategy or user-enabled fallback): the focused application
            // may otherwise copy unrelated content or trigger app-specific shortcut actions.
            if (!allowClipboardFallback)
            {
                return new SelectionPayload(
                    "error", "", false,
                    "未检测到选中文本（UIA 未发现选区）",
                    "none", windowClass, processName);
            }
        }

        return ReadViaClipboard("clipboard", sourceHwnd, windowClass, processName);
    }

    private static SelectionPayload ReadViaClipboard(
        string gate,
        IntPtr sourceHwnd,
        string? windowClass,
        string? processName)
    {
        string? text;
        string? clipboardError;
        try
        {
            text = ClipboardSelection.TryRead(sourceHwnd, out clipboardError, out var readOnlyWindow);
            if (readOnlyWindow != IntPtr.Zero)
            {
                var backupReason = clipboardError;
                var direct = ReadTextInWorker(readOnlyWindow);
                if (direct.Status == "success") return direct;
                clipboardError = $"{backupReason}；未发送复制快捷键；{direct.Error}";
            }
        }
        catch (Exception ex)
        {
            return new SelectionPayload(
                "error", "", false, FormatException(ex), gate, windowClass, processName);
        }

        if (!string.IsNullOrWhiteSpace(text))
        {
            return FromText(text, gate, windowClass, processName);
        }

        var detail = string.IsNullOrWhiteSpace(clipboardError) ? "未知原因" : clipboardError;
        var message = "uia".Equals(gate, StringComparison.Ordinal)
            ? $"检测到选区但复制未返回文本（{detail}）"
            : $"剪贴板复制未返回文本（{detail}）";
        return new SelectionPayload("error", "", false, message, gate, windowClass, processName);
    }

    private static SelectionPayload ReadTextInWorker(IntPtr hwnd)
    {
        SelectionPayload Failure(string reason) => new("error", "", false, reason, "none", null, null);
        // A defective UIA provider can crash GetText. Never run it in the persistent daemon.
        var start = new ProcessStartInfo(Environment.ProcessPath!) {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true,
            StandardOutputEncoding = Encoding.UTF8
        };
        start.ArgumentList.Add("--uia-text-only");
        start.ArgumentList.Add($"--hwnd={hwnd.ToInt64()}");
        using var worker = Process.Start(start);
        if (worker == null) return Failure("无法启动 UIA 只读进程");
        var output = worker.StandardOutput.ReadToEndAsync();
        if (!worker.WaitForExit(2000))
        {
            worker.Kill();
            return Failure("UIA 只读取词超时");
        }
        if (worker.ExitCode is not (0 or 2)) return Failure($"UIA 只读进程退出：{worker.ExitCode}");
        return JsonSerializer.Deserialize<SelectionPayload>(output.GetAwaiter().GetResult())
            ?? Failure("UIA 只读进程无结果");
    }

    private static SelectionPayload ReadTextOnly(IntPtr hwnd)
    {
        var (windowClass, processName) = WindowIdentity.Describe(hwnd);
        SelectionPayload Result(string? text) => FromText(text, "uia", windowClass, processName);
        if (hwnd == IntPtr.Zero || ClipboardSelection.ForegroundWindow() != hwnd) return Result(null);
        var candidates = CollectUiaCandidates(hwnd, out var root, out var focus);
        if (root == null) return Result(null);
        string? Read(IEnumerable<AutomationElement> elements)
        {
            foreach (var element in elements)
            {
                try
                {
                    if (!IsInSourceWindow(element, root) || element.Current.IsPassword ||
                        !element.TryGetCurrentPattern(TextPattern.Pattern, out var pattern) ||
                        pattern is not TextPattern tp || tp.SupportedTextSelection == SupportedTextSelection.None) continue;
                    var value = new StringBuilder();
                    foreach (var range in tp.GetSelection())
                    {
                        if (range.CompareEndpoints(TextPatternRangeEndpoint.Start, range, TextPatternRangeEndpoint.End) >= 0) continue;
                        var part = range.GetText(MaxTextLength + 1 - value.Length);
                        if (string.IsNullOrEmpty(part)) continue;
                        if (value.Length > 0) value.Append('\n');
                        value.Append(part);
                        if (value.Length > MaxTextLength) break;
                    }
                    if (!string.IsNullOrWhiteSpace(value.ToString())) return value.ToString();
                }
                catch (Exception) { /* Probe the next provider. */ }
            }
            return null;
        }
        var selected = Read(candidates);
        if (selected == null)
        {
            candidates.Clear();
            AddTextDescendants(candidates, DescendantRoot(root, focus));
            selected = Read(candidates);
        }
        return Result(ClipboardSelection.ForegroundWindow() == hwnd ? selected : null);
    }

    private static bool HasAnyUiaSelection(IntPtr sourceHwnd)
    {
        var candidates = CollectUiaCandidates(sourceHwnd, out var sourceRoot, out var focus);
        foreach (var candidate in candidates)
        {
            if (HasTextSelection(candidate))
            {
                return true;
            }
        }

        if (sourceRoot is not null)
        {
            candidates.Clear();
            AddTextDescendants(candidates, DescendantRoot(sourceRoot, focus));
            return candidates.Any(HasTextSelection);
        }

        return false;
    }

    // A sibling may retain a selection even though Ctrl+C targets the focused control.
    internal static T DescendantRoot<T>(T root, T? focus) where T : class => focus ?? root;

    private static List<AutomationElement> CollectUiaCandidates(IntPtr sourceHwnd, out AutomationElement? sourceRoot,
        out AutomationElement? focus)
    {
        var candidates = new List<AutomationElement>();
        sourceRoot = null;
        focus = null;

        if (sourceHwnd != IntPtr.Zero)
        {
            try
            {
                sourceRoot = AutomationElement.FromHandle(sourceHwnd);
            }
            catch (Exception)
            {
                // The source window may have closed between the hotkey and UIA lookup.
            }
        }

        // 焦点元素 + 祖先链只要约 5 次跨进程 COM 调用，且覆盖"光标在焦点控件里"的
        // 绝大多数场景，必须排在最前面；后代 BFS 是兜底，放在后面。
        try
        {
            var focused = AutomationElement.FocusedElement;
            if (sourceRoot is null || IsInSourceWindow(focused, sourceRoot))
            {
                focus = focused;
                var focusedCandidates = new List<AutomationElement>();
                AddCandidate(focusedCandidates, focused);
                AddAncestors(focusedCandidates);
                foreach (var candidate in focusedCandidates)
                {
                    AddCandidate(candidates, candidate);
                }
            }
        }
        catch (Exception)
        {
            // The source window lookup above may still have produced usable candidates.
        }

        if (sourceRoot is not null)
        {
            AddCandidate(candidates, sourceRoot);
        }

        return candidates;
    }

    private static bool IsInSourceWindow(AutomationElement element, AutomationElement sourceRoot)
    {
        try
        {
            if (element.Equals(sourceRoot))
            {
                return true;
            }

            var sourceHandle = sourceRoot.Current.NativeWindowHandle;
            var elementHandle = element.Current.NativeWindowHandle;
            if (sourceHandle != 0 && elementHandle != 0 && sourceHandle == elementHandle)
            {
                return true;
            }

            var walker = TreeWalker.ControlViewWalker;
            var current = element;
            for (var depth = 0; depth < MaxAncestorDepth; depth++)
            {
                var parent = walker.GetParent(current);
                if (parent is null)
                {
                    return false;
                }

                if (parent.Equals(sourceRoot))
                {
                    return true;
                }

                if (sourceHandle != 0 && parent.Current.NativeWindowHandle == sourceHandle)
                {
                    return true;
                }

                current = parent;
            }
        }
        catch (Exception)
        {
            return false;
        }

        return false;
    }

    private static void AddAncestors(List<AutomationElement> candidates)
    {
        var seeds = candidates.ToArray();
        var walker = TreeWalker.ControlViewWalker;
        foreach (var seed in seeds)
        {
            var current = seed;
            for (var depth = 0; depth < MaxAncestorDepth; depth++)
            {
                AutomationElement? parent;
                try
                {
                    parent = walker.GetParent(current);
                }
                catch (Exception)
                {
                    break;
                }

                if (parent is null)
                {
                    break;
                }

                AddCandidate(candidates, parent);
                current = parent;
            }
        }
    }

    private static void AddTextDescendants(List<AutomationElement> candidates, AutomationElement sourceRoot)
    {
        try
        {
            var walker = TreeWalker.ControlViewWalker;
            var queue = new Queue<AutomationElement>();
            EnqueueChildren(queue, walker, sourceRoot);
            var visited = 0;

            while (queue.Count > 0 && visited < MaxDescendantCandidates)
            {
                var candidate = queue.Dequeue();
                visited++;
                if (IsTextCandidate(candidate))
                {
                    AddCandidate(candidates, candidate);
                    // 命中一个带选区的文本控件即可停止整棵子树的遍历：
                    // 后续兄弟节点几乎不可能比它更相关。
                    if (HasTextSelection(candidate))
                    {
                        return;
                    }
                }

                EnqueueChildren(queue, walker, candidate);
            }
        }
        catch (Exception)
        {
            // Some providers reject descendant enumeration; focused/ancestor candidates remain usable.
        }
    }

    private static void EnqueueChildren(
        Queue<AutomationElement> queue,
        TreeWalker walker,
        AutomationElement parent)
    {
        AutomationElement? child;
        try
        {
            child = walker.GetFirstChild(parent);
        }
        catch (Exception)
        {
            return;
        }

        while (child is not null && queue.Count < MaxDescendantCandidates)
        {
            queue.Enqueue(child);
            try
            {
                child = walker.GetNextSibling(child);
            }
            catch (Exception)
            {
                break;
            }
        }
    }

    private static bool IsTextCandidate(AutomationElement element)
    {
        try
        {
            var controlTypeId = element.Current.ControlType.Id;
            return controlTypeId == ControlType.Document.Id
                   || controlTypeId == ControlType.Edit.Id
                   || controlTypeId == ControlType.Text.Id;
        }
        catch (Exception)
        {
            return false;
        }
    }

    private static void AddCandidate(List<AutomationElement> candidates, AutomationElement? candidate)
    {
        if (candidate is null)
        {
            return;
        }

        foreach (var existing in candidates)
        {
            try
            {
                if (existing.Equals(candidate))
                {
                    return;
                }
            }
            catch (Exception)
            {
                // Continue with a conservative duplicate check when a provider is already gone.
            }
        }

        candidates.Add(candidate);
    }

    // Detects whether `element` exposes a UIA TextPattern with a non-empty selection. This is used
    // solely as a gate before the clipboard (Ctrl+C) path. We deliberately do NOT call
    // TextPatternRange.GetText() here: on some out-of-process providers it crashes the process with
    // an AccessViolationException that .NET 8 cannot catch, surfacing exit code -1073741819.
    private static bool HasTextSelection(AutomationElement element)
    {
        try
        {
            if (!element.TryGetCurrentPattern(TextPattern.Pattern, out var patternObject)
                || patternObject is not TextPattern textPattern
                || textPattern.SupportedTextSelection == SupportedTextSelection.None)
            {
                return false;
            }

            return HasNonEmptyRange(textPattern.GetSelection(), range => range.CompareEndpoints(
                TextPatternRangeEndpoint.Start, range, TextPatternRangeEndpoint.End));
        }
        catch (Exception)
        {
            // Providers frequently expose TextPattern but reject GetSelection. Try the next candidate.
            return false;
        }
    }

    internal static bool HasNonEmptyRange<T>(T[]? ranges, Func<T, int> compareStartToEnd) =>
        ranges != null && ranges.Any(range => range != null && compareStartToEnd(range) < 0);

    private static IntPtr ParseSourceHwnd(string[] args)
    {
        foreach (var argument in args)
        {
            const string prefix = "--hwnd=";
            if (!argument.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            var value = argument[prefix.Length..];
            if (long.TryParse(value, NumberStyles.Integer, CultureInfo.InvariantCulture, out var hwnd)
                && hwnd > 0)
            {
                return new IntPtr(hwnd);
            }
        }

        return IntPtr.Zero;
    }

    private static SelectionPayload FromText(string? text, string gate, string? windowClass, string? processName)
    {
        var value = text ?? string.Empty;
        if (string.IsNullOrWhiteSpace(value))
        {
            return new SelectionPayload("error", "", false, "未检测到选中文本", gate, windowClass, processName);
        }

        var truncated = false;
        if (value.Length > MaxTextLength)
        {
            value = value[..MaxTextLength];
            truncated = true;
        }

        return new SelectionPayload("success", value, truncated, null, gate, windowClass, processName);
    }

    private static string FormatException(Exception exception)
    {
        var messages = new List<string>();
        for (var current = exception; current is not null; current = current.InnerException)
        {
            messages.Add($"{current.GetType().Name}: {current.Message}");
        }

        return string.Join(" --> ", messages);
    }

    private sealed record SelectionPayload(
        [property: JsonPropertyName("status")] string Status,
        [property: JsonPropertyName("text")] string Text,
        [property: JsonPropertyName("truncated")] bool Truncated,
        [property: JsonPropertyName("error")] string? Error,
        // gate 记录本次结果由哪条路径产出："uia"=UIA 门控放行后复制；"clipboard"=剪贴板路径
        // （clipboardOnly 直达或门控失败后的兜底）；"none"=UIA 门控未发现选区且未兜底。
        // 宿主凭 gate 区分"门控命中"与"兜底成功"，驱动按窗口类的策略学习。
        [property: JsonPropertyName("gate")] string? Gate,
        [property: JsonPropertyName("windowClass")] string? WindowClass,
        [property: JsonPropertyName("processName")] string? ProcessName);
}
