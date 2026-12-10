param([Parameter(Mandatory)][string]$Sidecar)
$ErrorActionPreference = 'Stop'
$exe = (Resolve-Path -LiteralPath $Sidecar).Path
Add-Type -AssemblyName System.Windows.Forms
Add-Type @"
using System.Runtime.InteropServices;
public static class SelectionTestClipboard {
    [DllImport("user32.dll")] public static extern bool OpenClipboard(System.IntPtr owner);
    [DllImport("user32.dll")] public static extern bool CloseClipboard();
    [DllImport("user32.dll")] public static extern uint GetClipboardSequenceNumber();
}
"@
$form = [Windows.Forms.Form]::new()
$box = [Windows.Forms.TextBox]::new()
$box.Text = 'prefix selected phrase suffix'
$form.Controls.Add($box)
$locked = $false
try {
    $form.Show()
    $form.Activate()
    $box.Focus() | Out-Null
    $box.Select(7,15)
    [Windows.Forms.Application]::DoEvents()
    # Never change the user's clipboard. Contention forces the real read-only path.
    $locked = [SelectionTestClipboard]::OpenClipboard($form.Handle)
    if (!$locked) { throw 'Cannot acquire clipboard lock for the test' }
    $before = [SelectionTestClipboard]::GetClipboardSequenceNumber()
    $start = [Diagnostics.ProcessStartInfo]::new($exe, "--hwnd=$($form.Handle.ToInt64())")
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $p = [Diagnostics.Process]::Start($start)
    try {
        $read = $p.StandardOutput.ReadToEndAsync()
        $timer = [Diagnostics.Stopwatch]::StartNew()
        while (!$p.HasExited -and $timer.ElapsedMilliseconds -lt 7000) {
            [Windows.Forms.Application]::DoEvents()
            Start-Sleep -Milliseconds 10
        }
        if (!$p.HasExited) { $p.Kill(); throw 'Sidecar timed out' }
        $reply = $read.GetAwaiter().GetResult() | ConvertFrom-Json
        if ($reply.status -ne 'success' -or $reply.text -cne 'selected phrase') {
            throw "Unexpected selection response: status=$($reply.status) error=$($reply.error)"
        }
        if ($before -ne [SelectionTestClipboard]::GetClipboardSequenceNumber()) { throw 'Clipboard changed' }
        'PASS: real Windows selection read with clipboard locked; sequence unchanged'
    } finally { $p.Dispose() }
} finally {
    if ($locked) { [SelectionTestClipboard]::CloseClipboard() | Out-Null }
    $form.Dispose()
}
