<#
.SYNOPSIS
    Build VibeToon (Krita-based line) on Windows and produce a portable VibeToon-windows-x64.zip.

.DESCRIPTION
    Krita does not build from a bare Visual Studio prompt: it needs Qt 5.15, KDE Frameworks 5 and
    ~30 third-party libraries. The supported way to get them on Windows is KDE Craft, which this
    script bootstraps on demand and then reuses (Craft is cached in $CraftRoot between runs).

    Pipeline:
      1. environment   - KDE Craft (bootstrap once) or explicit -QtDir/-KF5Dir
      2. configure     - CMake + Ninja + MSVC, Release
      3. build         - the whole tree (vibetoon.dll + vibetoon.exe stub + plugins)
      4. smoke (build) - `vibetoon.exe --version` must print a version and exit 0
      5. install/stage - cmake --install + windeployqt + Craft runtime DLLs
      6. smoke (stage) - `--version` again with PATH reduced to the staged folder, which is what
                         proves the portable archive will actually start on a clean machine
      7. package       - zip + SHA256

.PARAMETER CraftRoot
    KDE Craft installation root. Bootstrapped if missing (needs Python 3, ~1 h, several GB).

.PARAMETER QtDir / KF5Dir
    Use an existing Qt5/KF5 installation instead of Craft. Both must be provided together.

.PARAMETER SkipDeps
    Fail instead of bootstrapping Craft; use the current environment as-is.

.PARAMETER SmokeSeconds
    If > 0, additionally launch the GUI for that many seconds and require the process to survive
    (catches missing platform plugins and broken OpenGL fallback). Needs an interactive session.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -SkipDeps

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -CraftRoot D:\CraftRoot -SmokeSeconds 20
#>
[CmdletBinding()]
param(
    # Defaults are resolved in the script body below: Windows PowerShell 5.1 evaluates
    # parameter defaults in the *caller* scope, where $PSScriptRoot is empty.
    [string]$SourceDir,
    [string]$BuildDir,
    [string]$StageDir,
    [string]$CraftRoot = 'C:\CraftRoot',
    [string]$QtDir,
    [string]$KF5Dir,
    [ValidateSet('Release', 'RelWithDebInfo', 'Debug')]
    [string]$Config = 'Release',
    [int]$SmokeSeconds = 0,
    [string]$OutFile,
    [switch]$SkipDeps,
    [switch]$SkipSmoke,
    [switch]$KeepStage,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# --- script/repo root -------------------------------------------------------
# $PSScriptRoot is unreliable for parameter defaults under Windows PowerShell 5.1,
# so resolve everything here, in the script body (works in 5.1 and in 7+).
$ScriptRoot = if ($PSScriptRoot) { $PSScriptRoot }
              elseif ($MyInvocation.MyCommand.Path) { Split-Path -Parent $MyInvocation.MyCommand.Path }
              else { (Get-Location).Path }
$RepoRoot = (Resolve-Path (Join-Path $ScriptRoot '..\..')).Path

if (-not $SourceDir) { $SourceDir = $RepoRoot }
if (-not $BuildDir) { $BuildDir = Join-Path $RepoRoot 'build-windows' }
if (-not $StageDir) { $StageDir = Join-Path $RepoRoot 'stage-windows' }
if (-not $OutFile) { $OutFile = Join-Path $RepoRoot 'VibeToon-windows-x64.zip' }

function Write-Step([string]$Name) {
    Write-Host ''
    Write-Host "==> $Name" -ForegroundColor Cyan
}

function Write-Note([string]$Text) {
    Write-Host "    $Text" -ForegroundColor DarkGray
}

function Assert-LastExit([string]$What) {
    if ($LASTEXITCODE -ne 0) {
        throw "$What failed with exit code $LASTEXITCODE"
    }
}

function Invoke-Checked([string]$Exe, [string[]]$Arguments) {
    $pretty = "$Exe $($Arguments -join ' ')"
    if ($DryRun) {
        Write-Note "(dry) $pretty"
        return
    }
    Write-Note $pretty
    & $Exe @Arguments
    Assert-LastExit $pretty
}

function Get-ToolPath([string]$Name) {
    # Get-Command returns $null when the tool is missing, and reading .Source on $null throws
    # under Set-StrictMode (Windows PowerShell 5.1 included), so keep the check in here.
    $command = Get-Command $Name -ErrorAction SilentlyContinue
    if (-not $command) { return $null }
    return $command.Source
}

function Find-First([string[]]$Candidates) {
    foreach ($candidate in $Candidates) {
        if (Test-Path $candidate) { return (Resolve-Path $candidate).Path }
    }
    return $null
}

# $IsWindows exists only in PowerShell 6+; reading it under Set-StrictMode in Windows
# PowerShell 5.1 throws, so probe it defensively.
$isWindowsHost = [bool](Get-Variable -Name IsWindows -ValueOnly -ErrorAction SilentlyContinue)
if (-not $isWindowsHost -and ($env:OS -like '*Windows*')) { $isWindowsHost = $true }
if (-not $isWindowsHost) {
    throw 'build-windows.ps1 must run on Windows (Git Bash/WSL cannot build the MSVC target).'
}

Write-Host 'VibeToon Windows build' -ForegroundColor Green
Write-Note "script : $ScriptRoot"
Write-Note "source : $SourceDir"
Write-Note "build  : $BuildDir"
Write-Note "stage  : $StageDir"
Write-Note "config : $Config"
Write-Note "powershell: $($PSVersionTable.PSVersion)"

# ---------------------------------------------------------------- 0. preflight
# The build target is the *rebranded Krita tree*, which import-krita-base.sh lays down at the
# repository root (krita/CMakeLists.txt is one of its sub-projects). Without the import there is
# nothing to configure, so fail early with an actionable message instead of a CMake error.
$sourceMarker = Join-Path (Join-Path $SourceDir 'krita') 'CMakeLists.txt'
if (-not (Test-Path $sourceMarker)) {
    # Keep this block ASCII-only: Windows PowerShell 5.1 reads BOM-less .ps1 as ANSI,
    # and non-ASCII text here turns into a parse error on cp1251/cp866 systems.
    $hint = @(
        "Missing imported Krita source: $sourceMarker",
        '',
        'This script builds the REBRANDED Krita tree, which a fresh checkout does not have.',
        'Step 1 - import Krita v5.2.16 and rebrand it (one command):',
        '',
        '    tools\\krita\\import-krita-base.cmd',
        '',
        '    or:  pwsh -ExecutionPolicy Bypass -File tools\\krita\\import-krita-base.ps1 -Tag v5.2.16',
        '    or:  bash tools/krita/import-krita-base.sh --tag v5.2.16 --yes   (from Git Bash)',
        '',
        'Step 2 - run this build script again.',
        '',
        "Tree already somewhere else? Pass -SourceDir 'D:\path\to\repo'."
    ) -join [Environment]::NewLine
    if ($DryRun) {
        Write-Host ''
        Write-Warning $hint
        Write-Host ''
        Write-Note 'Dry run: continuing with the plan only.'
    }
    else {
        Write-Host ''
        Write-Host $hint -ForegroundColor Yellow
        Write-Host ''
        exit 2
    }
}

# ---------------------------------------------------------------- 1. environment
Write-Step '1/7 environment'

$cmake = Get-ToolPath 'cmake'
$ninja = Get-ToolPath 'ninja'
$craftEnv = $null

if ($QtDir -and $KF5Dir) {
    Write-Note "using explicit Qt/KF5: $QtDir ; $KF5Dir"
    $env:CMAKE_PREFIX_PATH = "$QtDir;$KF5Dir;$env:CMAKE_PREFIX_PATH"
}
elseif (Test-Path (Join-Path $CraftRoot 'bin\craft.exe')) {
    Write-Note "Craft found: $CraftRoot"
    $craftEnv = Find-First @(
        (Join-Path $CraftRoot 'CraftEnv.ps1'),
        (Join-Path $CraftRoot 'bin\CraftEnv.ps1'),
        (Join-Path $CraftRoot 'etc\CraftEnv.ps1')
    )
    if ($craftEnv -and -not $DryRun) {
        Write-Note "sourcing $craftEnv"
        # CraftEnv.ps1 is not written for Set-StrictMode: dot-sourcing it with strict mode on
        # fails on its own unset variables, so relax it for that call only.
        Set-StrictMode -Off
        . $craftEnv
        Set-StrictMode -Version Latest
    }
}
elseif ($SkipDeps) {
    Write-Warning "Craft not found at $CraftRoot and -SkipDeps was given; relying on the current PATH."
}
else {
    Write-Step '1/7 environment - bootstrapping KDE Craft (one-time, ~40-90 min, several GB)'
    $python = Get-ToolPath 'python'
    if (-not $python -and -not $DryRun) { throw 'Python 3 is required to bootstrap Craft.' }

    $bootstrap = Join-Path $env:TEMP 'CraftBootstrap.py'
    if (-not $DryRun) {
        Write-Note "downloading CraftBootstrap.py -> $bootstrap"
        Invoke-WebRequest -Uri 'https://raw.githubusercontent.com/KDE/craft/master/setup/CraftBootstrap.py' -OutFile $bootstrap
    }
    Invoke-Checked $python @($bootstrap, '--prefix', $CraftRoot, '--setup')
    $craftExe = Join-Path $CraftRoot 'bin\craft.exe'
    if (-not (Test-Path $craftExe) -and -not $DryRun) { throw "Craft bootstrap finished but $craftExe is missing." }

    # Install Krita's dependency tree. Craft also builds upstream Krita here - that is the price
    # of a guaranteed-correct dependency set; the build below still compiles *our* tree.
    Invoke-Checked $craftExe @('-i', 'krita')
    $craftEnv = Find-First @(
        (Join-Path $CraftRoot 'CraftEnv.ps1'),
        (Join-Path $CraftRoot 'bin\CraftEnv.ps1'),
        (Join-Path $CraftRoot 'etc\CraftEnv.ps1')
    )
    if ($craftEnv -and -not $DryRun) {
        Set-StrictMode -Off
        . $craftEnv
        Set-StrictMode -Version Latest
    }
}

if (-not $DryRun) {
    $cmake = Get-ToolPath 'cmake'
    if (-not $cmake) { throw 'cmake was not found on PATH after environment setup.' }
    $ninja = Get-ToolPath 'ninja'
    if (-not $ninja) { Write-Warning 'ninja not found; CMake will pick the default generator.' }
}

# ---------------------------------------------------------------- 2. configure
Write-Step '2/7 configure'
$configureArgs = @(
    '-S', $SourceDir,
    '-B', $BuildDir,
    "-DCMAKE_BUILD_TYPE=$Config",
    '-DBUILD_TESTING=OFF',
    '-DHIDE_SAFE_ASSERTS=OFF',
    "-DCMAKE_INSTALL_PREFIX=$StageDir"
)
if ($ninja) { $configureArgs += @('-G', 'Ninja') }
Invoke-Checked $cmake $configureArgs

# ---------------------------------------------------------------- 3. build
Write-Step '3/7 build'
$buildArgs = @('--build', $BuildDir, '--config', $Config, '--parallel')
Invoke-Checked $cmake $buildArgs

if ($DryRun) {
    Write-Host ''
    Write-Host 'Dry run finished; nothing was built.' -ForegroundColor Yellow
    return
}

$exe = Get-ChildItem -Path $BuildDir -Recurse -Filter 'vibetoon.exe' -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -notlike '*CMakeFiles*' } |
    Select-Object -First 1
if (-not $exe) { throw "vibetoon.exe not found under $BuildDir - check the build log." }
Write-Note "built: $($exe.FullName)"

# ---------------------------------------------------------------- 4. smoke (build tree)
Write-Step '4/7 smoke test (build tree)'
if ($SkipSmoke) {
    Write-Note 'skipped by -SkipSmoke'
}
else {
    $versionOutput = & $exe.FullName --version 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "vibetoon.exe --version exited with $LASTEXITCODE. Output: $versionOutput" }
    if ($versionOutput -notmatch '\d+\.\d+') { throw "vibetoon.exe --version printed no version: $versionOutput" }
    Write-Note ($versionOutput.Trim())
}

# ---------------------------------------------------------------- 5. install + stage
Write-Step '5/7 install and stage'
if (Test-Path $StageDir) { Remove-Item -Recurse -Force $StageDir }
Invoke-Checked $cmake @('--install', $BuildDir, '--config', $Config)

$stageBin = Join-Path $StageDir 'bin'
New-Item -ItemType Directory -Force -Path $stageBin | Out-Null

# Qt runtime + plugins
$windeployqt = Find-First @(
    (Join-Path $CraftRoot 'bin\windeployqt.exe'),
    (Join-Path $env:QTDIR 'bin\windeployqt.exe'),
    'C:\Qt\5.15.2\msvc2019_64\bin\windeployqt.exe'
)
if ($windeployqt) {
    Invoke-Checked $windeployqt @(
        '--release', '--no-translations', '--no-system-d3d-compiler',
        "--dir", $stageBin, (Join-Path $stageBin 'vibetoon.exe')
    )
}
else {
    Write-Warning 'windeployqt not found - Qt DLLs must be copied manually.'
}

# Non-Qt runtime DLLs (ICU, exiv2, KF5, ...) live in CraftRoot\bin next to Qt's.
if (Test-Path (Join-Path $CraftRoot 'bin')) {
    $copied = 0
    Get-ChildItem (Join-Path $CraftRoot 'bin') -Filter '*.dll' |
        Where-Object { $_.Name -notmatch 'd\.dll$' -and $_.Name -notmatch '^Qt5.*d\.dll$' } |
        ForEach-Object {
            $target = Join-Path $stageBin $_.Name
            if (-not (Test-Path $target)) { Copy-Item $_.FullName $target -Force; $copied++ }
        }
    Write-Note ("runtime DLLs copied from Craft: {0}" -f $copied)
}

# Qt plugin folders that Craft keeps outside the install prefix
foreach ($plugin in @('platforms', 'imageformats', 'styles', 'iconengines', 'bearer', 'printsupport')) {
    $src = Find-First @(
        (Join-Path $CraftRoot "plugins\$plugin"),
        (Join-Path $CraftRoot "bin\plugins\$plugin"),
        (Join-Path $CraftRoot "share\qt5\plugins\$plugin")
    )
    if ($src) {
        Copy-Item $src (Join-Path $stageBin $plugin) -Recurse -Force
        Write-Note "plugin dir: $plugin"
    }
}

# ---------------------------------------------------------------- 6. smoke (staged)
Write-Step '6/7 smoke test (staged, PATH isolated)'
$stagedExe = Join-Path $stageBin 'vibetoon.exe'
if (-not (Test-Path $stagedExe)) { throw "staged binary missing: $stagedExe" }
if (-not $SkipSmoke) {
    $savedPath = $env:PATH
    $env:PATH = "$stageBin;$env:SystemRoot\System32;$env:SystemRoot"
    try {
        $stagedOutput = & $stagedExe --version 2>&1 | Out-String
        if ($LASTEXITCODE -ne 0) {
            throw "staged vibetoon.exe --version failed ($LASTEXITCODE). Missing runtime DLL? $stagedOutput"
        }
        Write-Note ($stagedOutput.Trim())
        if ($SmokeSeconds -gt 0) {
            Write-Note "launching GUI for $SmokeSeconds s"
            $proc = Start-Process -FilePath $stagedExe -PassThru
            Start-Sleep -Seconds $SmokeSeconds
            if ($proc.HasExited) { throw "GUI exited early with code $($proc.ExitCode)" }
            Stop-Process -Id $proc.Id -Force
            Write-Note 'GUI stayed alive'
        }
    }
    finally {
        $env:PATH = $savedPath
    }
}

# ---------------------------------------------------------------- 7. package
Write-Step '7/7 package'
if (Test-Path $OutFile) { Remove-Item $OutFile -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory($StageDir, $OutFile, [System.IO.Compression.CompressionLevel]::Optimal, $true)
$sizeMb = [math]::Round((Get-Item $OutFile).Length / (1024 * 1024), 1)
$hash = (Get-FileHash $OutFile -Algorithm SHA256).Hash
Write-Host ''
Write-Host "archive : $OutFile" -ForegroundColor Green
Write-Host ("size    : {0} MB" -f $sizeMb)
Write-Host "sha256  : $hash"

if (-not $KeepStage) {
    Write-Note 'removing staging directory (-KeepStage to keep it)'
    Remove-Item -Recurse -Force $StageDir
}
