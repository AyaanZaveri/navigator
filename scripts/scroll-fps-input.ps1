# Send a burst of mouse wheel notches at a screen point (physical pixels).
param([string]$Action, [int]$X, [int]$Y)
$ErrorActionPreference = 'Stop'
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class ScrollFpsInput {
    [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx, dy, mouseData, dwFlags, time; public IntPtr extra; }
    [StructLayout(LayoutKind.Explicit)] struct INPUT { [FieldOffset(0)] public int type; [FieldOffset(8)] public MOUSEINPUT mi; }
    [DllImport("user32.dll")] static extern uint SendInput(uint count, INPUT[] inputs, int size);
    [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    public static uint Wheel(int delta) {
        var input = new INPUT[1];
        input[0].type = 0;
        input[0].mi.mouseData = delta;
        input[0].mi.dwFlags = 0x0800;
        return SendInput(1, input, Marshal.SizeOf(typeof(INPUT)));
    }
}
"@
[ScrollFpsInput]::SetProcessDPIAware() | Out-Null
$direction = switch ($Action) { 'flick-down' { -1 } 'flick-up' { 1 } default { exit 2 } }
[ScrollFpsInput]::SetCursorPos($X, $Y) | Out-Null
Start-Sleep -Milliseconds 150
$sent = 0
for ($i = 0; $i -lt 16; $i++) {
    $sent += [ScrollFpsInput]::Wheel(120 * $direction)
    Start-Sleep -Milliseconds 35
}
if ($sent -eq 16) { 'posted' } else { "unavailable: SendInput accepted $sent of 16" }
