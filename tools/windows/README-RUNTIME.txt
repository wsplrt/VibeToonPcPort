VibeToonPreview experimental x64 portable: runtime prerequisites

This image contains a JVM and the VibeToon JNI library; the canvas renders with
Windows Direct3D 11 (a system component). It does
NOT contain or install Microsoft's Visual C++ Redistributable or UCRT and is
not an installer or a release-ready package. The native binaries import
MSVCP140.dll, VCRUNTIME140.dll, VCRUNTIME140_1.dll and Windows UCRT API sets.
They also require the applicable Windows system, Direct3D 11 and JVM libraries.
A clean Windows machine and OS version have not been validated. The build is
Windows x64; check platform and driver compatibility independently.

Before launch, from this folder run in 64-bit Windows PowerShell:

  powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Check-Runtime.ps1

Exit 0 means the named system-search-path libraries loaded, not that their
versions, exports, other transitive dependencies or app startup are correct.
Exit 2 identifies load failures and Windows error codes; exit 3 means the
check could not run or the architecture is unsupported. The probe intentionally
does not search PATH or app-local DLLs and installs or downloads nothing.
For failures, ask an administrator to verify the current, supported x64
Microsoft Visual C++ Redistributable and Windows UCRT for the target system.
Microsoft's instructions: https://learn.microsoft.com/cpp/windows/latest-supported-vc-redist
Installing anything, including prerequisites, remains a human decision. Do
not copy arbitrary DLLs from third-party websites. A clean-machine test and
review of Microsoft distribution rights remain open.

If the launcher or bundled JVM itself fails before the app starts, run the
preflight separately; no in-app message can be guaranteed in that case. If
JNI loading fails later, it can be Direct3D 11 (d3d11/dxgi/d3dcompiler), JAWT,
MSVC/UCRT, architecture, or another dependency; the probe does not distinguish all causes.

To start the editor, launch VibeToonPreview.exe. Use New Project for a blank
canvas or Open File for a PSD. Pause timeline playback before drawing. Use
File > Export to write a PNG, ZIP, GIF, or MOV. The Layer tab isolates the
selected layer for editing in the shared project; edits stay synchronized, and
exports always include the full project.

SHA256SUMS.txt is generated from this exact portable image. Verify it against
the extracted folder with the repository's tools/windows/check_package_manifest.py
before replacing an existing installation.
