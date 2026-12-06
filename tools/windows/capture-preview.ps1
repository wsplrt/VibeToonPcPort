# Best-effort CI screenshot of the actual prototype window, not a visual test.
param(
    [Parameter(Mandatory=$true)][string]$Exe,
    [Parameter(Mandatory=$true)][string]$Psd,
    [Parameter(Mandatory=$true)][string]$Output
)
$ErrorActionPreference = 'Stop'
$proc = $null
$bitmap = $null
$graphics = $null
$stdout = $null
$stderr = $null
try {
    $Exe = (Resolve-Path -LiteralPath $Exe).Path
    $Psd = (Resolve-Path -LiteralPath $Psd).Path
    Add-Type -AssemblyName System.Drawing
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Collections.Generic;
using System.Text;
public static class VibeToonCaptureWindow {
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)] public static extern IntPtr FindWindowW(string cls, string title);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hwnd, out RECT rect);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hwnd);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);
    private delegate bool EnumWindowsProc(IntPtr hwnd, IntPtr data);
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindowsProc callback, IntPtr data);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowTextW(IntPtr hwnd, StringBuilder text, int length);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassNameW(IntPtr hwnd, StringBuilder text, int length);
    private static string Safe(string s) {
        var b = new StringBuilder();
        foreach (char c in s) b.Append(char.IsControl(c) ? '?' : c);
        return b.ToString();
    }
    // Only exact title AND AWT class on the supplied PID; reject ambiguity in caller.
    public static IntPtr[] OwnPreviewWindows(uint processId) {
        var result = new List<IntPtr>();
        EnumWindows((hwnd, data) => {
            uint pid; GetWindowThreadProcessId(hwnd, out pid);
            if (pid != processId) return true;
            var title = new StringBuilder(257); var cls = new StringBuilder(257);
            GetWindowTextW(hwnd, title, title.Capacity); GetClassNameW(hwnd, cls, cls.Capacity);
            if (title.ToString() == "VibeToon Windows renderer preview" && cls.ToString() == "SunAwtFrame") result.Add(hwnd);
            return result.Count < 2;
        }, IntPtr.Zero);
        return result.ToArray();
    }
    // Restrict diagnostics to our launched PID, never enumerate other applications' titles.
    public static string[] OwnWindows(uint processId) {
        var result = new List<string>();
        EnumWindows((hwnd, data) => {
            uint pid; GetWindowThreadProcessId(hwnd, out pid);
            if (pid != processId) return true;
            if (result.Count >= 16) return false;
            var title = new StringBuilder(257); var cls = new StringBuilder(257);
            GetWindowTextW(hwnd, title, title.Capacity); GetClassNameW(hwnd, cls, cls.Capacity);
            result.Add("class=" + Safe(cls.ToString()) + "; title=" + Safe(title.ToString()) + "; visible=" + IsWindowVisible(hwnd) + "; minimized=" + IsIconic(hwnd));
            return true;
        }, IntPtr.Zero);
        return result.ToArray();
    }
}
'@
    $stdout = Join-Path $env:RUNNER_TEMP 'preview-screenshot-stdout.txt'
    $stderr = Join-Path $env:RUNNER_TEMP 'preview-screenshot-stderr.txt'
    $proc = Start-Process -FilePath $Exe -WorkingDirectory (Split-Path -Parent $Exe) -ArgumentList @("`"--psd=$Psd`"") -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru
    $hwnd = [IntPtr]::Zero
    $ownerPid = 0
    $ownerStart = $null
    $decoded = $false
    $launchStart = $proc.StartTime
    $launchSession = $proc.SessionId
    function Get-VerifiedPreviewProcesses {
        # The launcher may spawn another instance of the packaged exe. Restrict to direct
        # children of the still-live launcher, same executable and session, created after it.
        $ids = [System.Collections.Generic.List[int]]::new()
        $ids.Add($proc.Id)
        try {
            @(Get-CimInstance Win32_Process -Filter "ParentProcessId = $($proc.Id)" | Select-Object -First 16) | ForEach-Object { $ids.Add([int]$_.ProcessId) }
        } catch { Write-Host 'Child-process lookup unavailable; only launched PID can be checked.' }
        foreach ($id in $ids) {
            try {
                $p = Get-Process -Id $id -ErrorAction Stop
                if (!$p.HasExited -and $p.SessionId -eq $launchSession -and $p.StartTime -ge $launchStart -and
                    [string]::Equals($p.Path, $Exe, [StringComparison]::OrdinalIgnoreCase)) { $p }
            } catch { } # inaccessible or exited; do not authorize
        }
    }
    Write-Host "Capture environment: userInteractive=$([Environment]::UserInteractive); session=$([System.Diagnostics.Process]::GetCurrentProcess().SessionId); virtualScreen=$([System.Windows.Forms.SystemInformation]::VirtualScreen)"
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Seconds 1
        if ($proc.HasExited) { throw "Preview process exited: $($proc.ExitCode)" }
        $matches = @()
        foreach ($candidate in @(Get-VerifiedPreviewProcesses)) {
            foreach ($window in @([VibeToonCaptureWindow]::OwnPreviewWindows([uint32]$candidate.Id))) {
                $matches += [pscustomobject]@{ Window = $window; Pid = $candidate.Id; Start = $candidate.StartTime }
            }
        }
        if ($matches.Count -gt 1) { throw 'Multiple matching owned preview windows; refusing capture' }
        if ($matches.Count -eq 1) { $hwnd = $matches[0].Window; $ownerPid = $matches[0].Pid; $ownerStart = $matches[0].Start }
        else { $hwnd = [IntPtr]::Zero }
        $logs = @($stdout, $stderr) | Where-Object { Test-Path -LiteralPath $_ } | ForEach-Object { Get-Content -LiteralPath $_ -Raw }
        $decoded = [bool]($logs -match 'VT/Native: decode layer')
        if ($hwnd -ne [IntPtr]::Zero -and $decoded) { break }
    }
    Write-Host "Capture observations: windowFound=$($hwnd -ne [IntPtr]::Zero); decoderMessageSeen=$decoded"
    if ($hwnd -eq [IntPtr]::Zero -or !$decoded) {
        $owned = @([VibeToonCaptureWindow]::OwnWindows([uint32]$proc.Id))
        Write-Host "Capture owned top-level window count (up to 16): $($owned.Count); launched PID=$($proc.Id)"
        foreach ($item in $owned) { Write-Host "Capture own window: $item" }
        Write-Host 'No verified matching window and decoder evidence; only direct children and this desktop were checked.'
        throw 'Required window and decoder evidence were not both observed within 30 seconds'
    }
    # Revalidate ownership and creation time to reduce PID-reuse risk before capture.
    [uint32]$windowPid = 0
    [void][VibeToonCaptureWindow]::GetWindowThreadProcessId($hwnd, [ref]$windowPid)
    $verified = @(Get-VerifiedPreviewProcesses | Where-Object { $_.Id -eq $ownerPid -and $_.StartTime -eq $ownerStart })
    if ($proc.HasExited -or $windowPid -ne $ownerPid -or $verified.Count -ne 1 -or
        @([VibeToonCaptureWindow]::OwnPreviewWindows([uint32]$ownerPid) | Where-Object { $_ -eq $hwnd }).Count -ne 1) {
        throw 'Preview ownership changed; refusing capture'
    }
    Write-Host "Capture verified owner PID=$ownerPid; launched PID=$($proc.Id); direct child=$($ownerPid -ne $proc.Id)"
    if (![VibeToonCaptureWindow]::IsWindowVisible($hwnd) -or [VibeToonCaptureWindow]::IsIconic($hwnd)) { throw 'Preview window is hidden or minimized' }
    [void][VibeToonCaptureWindow]::SetForegroundWindow($hwnd)
    Start-Sleep -Seconds 2
    if ([VibeToonCaptureWindow]::GetForegroundWindow() -ne $hwnd) { throw 'Could not bring preview to foreground on the CI desktop' }
    $rect = New-Object VibeToonCaptureWindow+RECT
    if (![VibeToonCaptureWindow]::GetWindowRect($hwnd, [ref]$rect)) { throw 'GetWindowRect failed' }
    $w = $rect.Right - $rect.Left; $h = $rect.Bottom - $rect.Top
    $screen = [System.Windows.Forms.SystemInformation]::VirtualScreen
    if ($w -le 0 -or $h -le 0 -or $rect.Left -lt $screen.Left -or $rect.Top -lt $screen.Top -or $rect.Right -gt $screen.Right -or $rect.Bottom -gt $screen.Bottom) { throw 'Window is outside the visible desktop' }
    $bitmap = New-Object System.Drawing.Bitmap($w, $h)
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.CopyFromScreen($rect.Left, $rect.Top, 0, 0, $bitmap.Size)
    # Reject a completely blank capture, common on locked/headless desktops.
    $colors = [System.Collections.Generic.HashSet[int]]::new()
    for ($y = 0; $y -lt $h; $y += 16) { for ($x = 0; $x -lt $w; $x += 16) { [void]$colors.Add($bitmap.GetPixel($x, $y).ToArgb()) } }
    if ($colors.Count -lt 4) { throw 'Desktop capture appears blank; image not saved' }
    $bitmap.Save($Output, [System.Drawing.Imaging.ImageFormat]::Png)
    Write-Host "Captured foreground prototype window with decoded isolated layer: $Output; visual content requires human inspection."
    exit 0
} catch {
    Write-Host "Screenshot unavailable: $($_.Exception.Message)"
    # Preserve bounded application logs in the CI report, even when capture fails.
    foreach ($path in @($stdout, $stderr)) {
        if ($path -and (Test-Path -LiteralPath $path)) {
            try { Get-Content -LiteralPath $path -Tail 20 | ForEach-Object { Write-Host "APP $(Split-Path -Leaf $path): $_" } }
            catch { Write-Host "Could not read capture log: $($_.Exception.Message)" }
        }
    }
    exit 2
} finally {
    if ($graphics) { $graphics.Dispose() }
    if ($bitmap) { $bitmap.Dispose() }
    if ($proc -and !$proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
}
