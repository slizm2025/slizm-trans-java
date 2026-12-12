using Gate = SlizmTrans.Native.UiaSelection.Program;
using SlizmTrans.Native.UiaSelection;

static void Check(bool condition, string description)
{
    if (!condition) throw new InvalidOperationException(description);
    Console.WriteLine("PASS: " + description);
}

static bool HasSelection(params (int Start, int End)[] ranges) =>
    Gate.HasNonEmptyRange(ranges, r => r.Start.CompareTo(r.End));

Check(!HasSelection(), "no ranges");
Check(!HasSelection((3, 3)), "a caret is not a selection");
Check(HasSelection((3, 3), (5, 7)), "a later nonempty range is a selection");

var caret = new Node(null);
var document = new Node(null, new Node("selected"));
var window = new Node(null, caret, document);
string? Find(Node node) => node.Selection ?? node.Children.Select(Find).FirstOrDefault(text => text != null);
Check(Find(Gate.DescendantRoot(window, caret)) == null, "a focused caret excludes a sibling selection");
Check(Find(Gate.DescendantRoot(window, document)) == "selected", "focused document descendants remain searchable");
Check(Find(Gate.DescendantRoot(window, window)) == "selected", "window focus permits document lookup");
Check(Find(Gate.DescendantRoot(window, null)) == "selected", "missing focus preserves window fallback");

uint[] supported = [13, 0xc001];
var data = new Dictionary<uint, byte[]> { [13] = [65, 0], [0xc001] = [1, 2, 3] };
var full = ClipboardSelection.CaptureFormats(supported, supported, f => data[f], out _);
Check(full != null && full.Count == 2 && full.All(e => e.Value.SequenceEqual(data[e.Key])),
    "text and registered format are both backed up");
Check(ClipboardSelection.CaptureFormats([13, 99], supported, f => data[f], out var refused) == null && refused == 99,
    "a second unsupported format prevents copying");
Check(ClipboardSelection.CaptureFormats(supported, supported, f => f == 13 ? data[f] : null, out refused) == null && refused == 0xc001,
    "a second unreadable format prevents copying");
Check(ClipboardSelection.CaptureFormats([], supported, f => data[f], out _) is { Count: 0 },
    "an empty clipboard is distinct from a failed backup");

uint[] oleText = [13, 49161, 49171, 16, 1, 7];
Check(ClipboardSelection.CaptureFormats(oleText, [13, 16, 1, 7],
        _ => throw new Exception("must not render OLE payloads"), out refused) == null && refused == 49161,
    "OLE text selects the read-only route before rendering or snapshotting any format");

record Node(string? Selection, params Node[] Children);
