# Standalone, non-installing diagnostic for the experimental x64 portable image.
# Exit codes: 0 = probes loaded, 2 = at least one failed, 3 = unsupported/check error.
param([switch]$SelfTestMissingDll)
$ErrorActionPreference = 'Stop'
try {
    if ($env:OS -ne 'Windows_NT' -or ![Environment]::Is64BitOperatingSystem -or ![Environment]::Is64BitProcess) {
        Write-Host 'Runtime check requires 64-bit Windows and 64-bit PowerShell.'
        exit 3
    }
    # Explicitly probe Windows system libraries, not DLLs from PATH or the current folder.
    # GetLastWin32Error is diagnostic only: a failure does not identify a missing transitive dependency.
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class VibeToonSystemDllProbe {
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern IntPtr LoadLibraryExW(string name, IntPtr reserved, uint flags);
    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern bool FreeLibrary(IntPtr handle);
}
'@
    $names = if ($SelfTestMissingDll) { @('vibetoon-s6-missing-runtime-test-7a15f42.dll') } else {
        @('msvcp140.dll', 'vcruntime140.dll', 'vcruntime140_1.dll', 'ucrtbase.dll', 'api-ms-win-crt-runtime-l1-1-0.dll')
    }
    $failed = @()
    foreach ($name in $names) {
        # LOAD_LIBRARY_SEARCH_SYSTEM32 also avoids trusting the calling directory.
        $handle = [VibeToonSystemDllProbe]::LoadLibraryExW($name, [IntPtr]::Zero, 0x00000800)
        if ($handle -eq [IntPtr]::Zero) {
            $code = [Runtime.InteropServices.Marshal]::GetLastWin32Error()
            $failed += "$name (Windows error $code)"
        } else {
            [void][VibeToonSystemDllProbe]::FreeLibrary($handle)
        }
    }
    if ($SelfTestMissingDll) {
        if ($failed.Count -ne 1) { Write-Host 'Runtime diagnostic self-test did not fail as expected.'; exit 3 }
        Write-Host "SIMULATED missing-library diagnostic: $($failed -join ', ')"
        exit 2
    }
    if ($failed.Count -gt 0) {
        Write-Host "Runtime check: unable to load $($failed -join ', ') from the Windows system search path."
        Write-Host 'The x64 Microsoft Visual C++ Redistributable and Windows UCRT may be missing, damaged or too old. Consult README-RUNTIME.txt and your administrator; this check installs nothing.'
        Write-Host 'The missing item may instead be a dependency of a listed DLL; this is not a complete loader diagnosis.'
        exit 2
    }
    Write-Host 'Runtime check: listed MSVC and UCRT libraries loaded from the Windows system search path. Version, app startup, GPU and all other dependencies remain unverified.'
    exit 0
} catch {
    Write-Host "Runtime check could not run: $($_.Exception.Message)"
    exit 3
}
