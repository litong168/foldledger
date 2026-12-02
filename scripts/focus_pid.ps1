# Focus an existing window by process id (ASCII only, avoids Chinese process-name lookups).
param([Parameter(Mandatory = $true)][int]$ProcId)
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class WinFocus {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
    [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
}
"@
$proc = Get-Process -Id $ProcId -ErrorAction Stop
$hwnd = $proc.MainWindowHandle
if ($hwnd -eq [IntPtr]::Zero) { throw "process $ProcId has no main window handle" }
[WinFocus]::ShowWindow($hwnd, 9) | Out-Null
$fg = [WinFocus]::GetForegroundWindow()
$fgPid = 0
[WinFocus]::GetWindowThreadProcessId($fg, [ref]$fgPid) | Out-Null
[WinFocus]::AttachThreadInput([WinFocus]::GetCurrentThreadId(), $fgPid, $true) | Out-Null
[WinFocus]::BringWindowToTop($hwnd) | Out-Null
$ok = [WinFocus]::SetForegroundWindow($hwnd)
[WinFocus]::AttachThreadInput([WinFocus]::GetCurrentThreadId(), $fgPid, $false) | Out-Null
Write-Output ("focused=" + $ok + " hwnd=" + $hwnd)
