using System.Globalization;
using System.IO;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Windows.Automation;

namespace SlizmTrans.Native.UiaSelection;

internal static class Program
{
    private const int MaxTextLength = 8000;
    private const int MaxAncestorDepth = 16;
    private const int MaxDescendantCandidates = 1024;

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

            var sourceHwnd = ParseSourceHwnd(args);
            var result = ReadSelection(sourceHwnd);
            Console.Out.Write(JsonSerializer.Serialize(result));
            return result.Status.Equals("success", StringComparison.OrdinalIgnoreCase) ? 0 : 2;
        }
        catch (Exception ex)
        {
            var failure = new SelectionPayload("error", "", false, FormatException(ex));
            Console.Out.Write(JsonSerializer.Serialize(failure));
            return 1;
        }
    }

    private static SelectionPayload ReadSelection(IntPtr sourceHwnd)
    {
        Exception? uiaException = null;
        try
        {
            var uiaText = TryReadUiaSelection(sourceHwnd);
            if (!string.IsNullOrWhiteSpace(uiaText))
            {
                return FromText(uiaText);
            }
        }
        catch (Exception ex)
        {
            uiaException = ex;
        }

        string? clipboardText;
        string? clipboardError;
        try
        {
            clipboardText = ClipboardSelection.TryRead(sourceHwnd, out clipboardError);
        }
        catch (Exception ex)
        {
            clipboardText = null;
            clipboardError = FormatException(ex);
        }

        if (!string.IsNullOrWhiteSpace(clipboardText))
        {
            return FromText(clipboardText);
        }

        var details = new List<string>();
        if (uiaException is not null)
        {
            details.Add($"UIA: {FormatException(uiaException)}");
        }

        if (!string.IsNullOrWhiteSpace(clipboardError))
        {
            details.Add($"剪贴板回退: {clipboardError}");
        }

        var suffix = details.Count == 0 ? "" : $"（{string.Join("；", details)}）";
        return new SelectionPayload(
            "error",
            "",
            false,
            $"未检测到选中文本（UIA TextPattern 和 Ctrl+C 回退均未返回内容）{suffix}");
    }

    private static string? TryReadUiaSelection(IntPtr sourceHwnd)
    {
        for (var attempt = 0; attempt < 2; attempt++)
        {
            var text = TryReadUiaSelectionOnce(sourceHwnd);
            if (!string.IsNullOrWhiteSpace(text) || attempt == 1)
            {
                return text;
            }

            Thread.Sleep(100);
        }

        return null;
    }

    private static string? TryReadUiaSelectionOnce(IntPtr sourceHwnd)
    {
        var candidates = new List<AutomationElement>();
        AutomationElement? sourceRoot = null;

        if (sourceHwnd != IntPtr.Zero)
        {
            try
            {
                sourceRoot = AutomationElement.FromHandle(sourceHwnd);
                AddCandidate(candidates, sourceRoot);
                AddTextDescendants(candidates, sourceRoot);
            }
            catch (Exception)
            {
                // The source window may have closed between the hotkey and UIA lookup.
            }
        }

        try
        {
            var focused = AutomationElement.FocusedElement;
            if (sourceRoot is null || IsInSourceWindow(focused, sourceRoot))
            {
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
            // Clipboard fallback can still work when UIA focus lookup is unavailable.
        }

        foreach (var candidate in candidates)
        {
            if (TryReadTextPattern(candidate, out var text))
            {
                return text;
            }
        }

        return null;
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

    private static bool TryReadTextPattern(AutomationElement element, out string? text)
    {
        text = null;
        try
        {
            if (!element.TryGetCurrentPattern(TextPattern.Pattern, out var patternObject)
                || patternObject is not TextPattern textPattern
                || textPattern.SupportedTextSelection == SupportedTextSelection.None)
            {
                return false;
            }

            var ranges = textPattern.GetSelection();
            if (ranges is not { Length: > 0 })
            {
                return false;
            }

            var builder = new StringBuilder();
            foreach (var range in ranges)
            {
                if (range is null)
                {
                    continue;
                }

                var remaining = MaxTextLength + 1 - builder.Length;
                if (remaining <= 0)
                {
                    break;
                }

                var rangeText = range.GetText(remaining);
                if (string.IsNullOrWhiteSpace(rangeText))
                {
                    continue;
                }

                if (builder.Length > 0)
                {
                    builder.AppendLine();
                }

                builder.Append(rangeText);
            }

            if (builder.Length == 0 || string.IsNullOrWhiteSpace(builder.ToString()))
            {
                return false;
            }

            text = builder.ToString();
            return true;
        }
        catch (Exception)
        {
            // Providers frequently expose TextPattern but reject GetSelection. Try the next candidate.
            return false;
        }
    }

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

    private static SelectionPayload FromText(string? text)
    {
        var value = text?.Trim() ?? string.Empty;
        if (string.IsNullOrWhiteSpace(value))
        {
            return new SelectionPayload("error", "", false, "未检测到选中文本");
        }

        var truncated = false;
        if (value.Length > MaxTextLength)
        {
            value = value[..MaxTextLength];
            truncated = true;
        }

        return new SelectionPayload("success", value, truncated, null);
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
        [property: JsonPropertyName("error")] string? Error);
}
