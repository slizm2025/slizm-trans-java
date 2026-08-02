using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Windows.Automation;
using System.Windows.Threading;

namespace SlizmTrans.Native.UiaSelection;

internal static class Program
{
    private const int MaxTextLength = 8000;

    [STAThread]
    private static int Main()
    {
        Console.OutputEncoding = Encoding.UTF8;
        try
        {
            _ = Dispatcher.CurrentDispatcher;
            var result = ReadSelection();
            Console.Out.Write(JsonSerializer.Serialize(result));
            return result.Status.Equals("success", StringComparison.OrdinalIgnoreCase) ? 0 : 2;
        }
        catch (Exception ex)
        {
            var failure = new SelectionPayload("error", "", false, ex.Message);
            Console.Out.Write(JsonSerializer.Serialize(failure));
            return 1;
        }
    }

    private static SelectionPayload ReadSelection()
    {
        var focused = AutomationElement.FocusedElement;
        if (focused is null)
        {
            return new SelectionPayload("error", "", false, "没有焦点元素");
        }

        if (focused.TryGetCurrentPattern(TextPattern.Pattern, out var textPatternObj)
            && textPatternObj is TextPattern textPattern)
        {
            var ranges = textPattern.GetSelection();
            if (ranges is { Length: > 0 })
            {
                var builder = new StringBuilder();
                foreach (var range in ranges)
                {
                    builder.Append(range.GetText(MaxTextLength + 1));
                }

                return FromText(builder.ToString());
            }
        }

        if (focused.TryGetCurrentPattern(ValuePattern.Pattern, out var valuePatternObj)
            && valuePatternObj is ValuePattern valuePattern)
        {
            return FromText(valuePattern.Current.Value);
        }

        var name = focused.Current.Name;
        if (!string.IsNullOrWhiteSpace(name))
        {
            return FromText(name);
        }

        return new SelectionPayload("error", "", false, "未检测到选中文本");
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

    private sealed record SelectionPayload(
        [property: JsonPropertyName("status")] string Status,
        [property: JsonPropertyName("text")] string Text,
        [property: JsonPropertyName("truncated")] bool Truncated,
        [property: JsonPropertyName("error")] string? Error);
}