<#
.SYNOPSIS
    Windows wrapper for tools/krita/import-krita-base.sh (imports Krita v5.2.16 and rebrands it).

.DESCRIPTION
    The importer is a POSIX shell script, so on Windows it needs Git Bash (MSYS2). This wrapper
    locates bash.exe (Git for Windows, user-scope install, scoop/winget layouts, or derived from
    the git.exe that is on PATH), refuses the WSL System32 stub, and runs the import.

    Output of this wrapper is ASCII-only on purpose: Windows PowerShell 5.1 reads a BOM-less .ps1
    as ANSI, and non-ASCII text would break parsing on non-UTF-8 code pages.

.PARAMETER Tag
    Krita git tag to import (default: v5.2.16, the current stable 5.2 branch tag).

.PARAMETER Push
    Also push the created branches to origin (off by default; you can push later yourself).

.PARAMETER DryRun
    Print the 13-step plan without touching the working tree.

.PARAMETER BashPath
    Explicit path to bash.exe when auto-detection picks the wrong one.

.EXAMPLE
    pwsh -ExecutionPolicy Bypass -File tools\krita\import-krita-base.ps1 -Tag v5.2.16

.EXAMPLE
    pwsh -ExecutionPolicy Bypass -File tools\krita\import-krita-base.ps1 -Tag v5.2.16 -DryRun

.NOTES
    Files extracted from a downloaded zip carry a Mark-of-the-Web, and an AllSigned/RemoteSigned
    policy then blocks every unsigned .ps1. Either pass -ExecutionPolicy Bypass (as above), or
    unlock the tree once:  Get-ChildItem -Recurse | Unblock-File
    The batch launcher tools\krita\import-krita-base.cmd sidesteps the execution policy entirely.
#>
[CmdletBinding()]
param(
    [string]$Tag = 'v5.2.16',
    [switch]$Push,
    [switch]$DryRun,
    [string]$BashPath
)

$ErrorActionPreference = 'Stop'

$ScriptRoot = if ($PSScriptRoot) { $PSScriptRoot }
              elseif ($MyInvocation.MyCommand.Path) { Split-Path -Parent $MyInvocation.MyCommand.Path }
              else { (Get-Location).Path }
$RepoRoot = (Resolve-Path (Join-Path $ScriptRoot '..\..')).Path
$importer = Join-Path $ScriptRoot 'import-krita-base.sh'

if (-not (Test-Path $importer)) { throw "Importer not found: $importer" }

function Note([string]$Text) { Write-Host "    $Text" -ForegroundColor DarkGray }

Write-Host 'VibeToon Krita import (Windows wrapper)' -ForegroundColor Green
Note "repo    : $RepoRoot"
Note "tag     : $Tag"
Note "dry run : $([bool]$DryRun)"

# ------------------------------------------------------------------ git repository?
$gitProbe = Get-Command git -ErrorAction SilentlyContinue
if (-not $gitProbe) {
    throw 'git was not found on PATH. Install Git for Windows (https://git-scm.com/download/win).'
}
Push-Location $RepoRoot
try {
    $null = & git rev-parse --git-dir 2>$null
    $isRepo = ($LASTEXITCODE -eq 0)
}
finally { Pop-Location }
if (-not $isRepo) {
    throw ("$RepoRoot is not a git repository. From the extracted archive run: " +
           "git init -q; git add -A; git commit -qm kit")
}

# ------------------------------------------------------------------ python 3
$python = Get-Command python -ErrorAction SilentlyContinue
$python3 = Get-Command python3 -ErrorAction SilentlyContinue
if (-not $python -and -not $python3) {
    Write-Warning 'Python 3 was not found on PATH: the rebrand step and the verifier need it.'
    Write-Warning 'Install Python 3.10+ with "Add python.exe to PATH", then re-run this command.'
}

# ------------------------------------------------------------------ bash
$candidates = New-Object System.Collections.Generic.List[string]
if ($BashPath) { $candidates.Add($BashPath) }

$onPath = Get-Command bash -ErrorAction SilentlyContinue
if ($onPath) { $candidates.Add($onPath.Source) }

$gitPath = $gitProbe.Source
if ($gitPath) {
    $gitDir = Split-Path -Parent $gitPath                       # ...\Git\cmd  (or ...\minGit\cmd)
    $candidates.Add((Join-Path $gitDir 'bash.exe'))
    $candidates.Add((Join-Path (Split-Path -Parent $gitDir) 'bin\bash.exe'))
    $root = Split-Path -Parent (Split-Path -Parent $gitDir)
    if ($root) { $candidates.Add((Join-Path $root 'bin\bash.exe')) }
}

foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA, $env:USERPROFILE)) {
    if ($base) {
        $candidates.Add((Join-Path $base 'Git\bin\bash.exe'))
        $candidates.Add((Join-Path $base 'Programs\Git\bin\bash.exe'))
        $candidates.Add((Join-Path $base 'scoop\apps\git\current\bin\bash.exe'))
    }
}

$bash = $null
$wslOnly = $false
foreach ($candidate in $candidates) {
    if (-not $candidate) { continue }
    if (-not (Test-Path -LiteralPath $candidate)) { continue }
    if ($candidate -like '*\System32\bash.exe') { $wslOnly = $true; continue }   # WSL stub, not MSYS2
    $bash = (Resolve-Path -LiteralPath $candidate).Path
    break
}

if (-not $bash) {
    $msg = @(
        'Git Bash (bash.exe) was not found.',
        'The importer is a POSIX shell script, so it needs Git for Windows (MSYS2), not WSL.',
        '',
        '  Install:  winget install --id Git.Git -e',
        '  or download https://git-scm.com/download/win and keep the default components.',
        '',
        'Then re-run this command, or point at it explicitly:',
        '  pwsh -File tools\krita\import-krita-base.ps1 -BashPath "C:\Program Files\Git\bin\bash.exe"',
        'Alternatively open "Git Bash" from the Start menu, cd to the repo and run:',
        '  bash tools/krita/import-krita-base.sh --tag ' + $Tag + ' --yes'
    ) -join [Environment]::NewLine
    if ($wslOnly) { $msg += ([Environment]::NewLine + 'Only the WSL stub (C:\Windows\System32\bash.exe) was found, and it is not usable here.') }
    Write-Host ''
    Write-Host $msg -ForegroundColor Yellow
    Write-Host ''
    exit 3
}

Note "bash    : $bash"

# ------------------------------------------------------------------ run
$unixRoot = $RepoRoot -replace '\\', '/'
$importArgs = "bash tools/krita/import-krita-base.sh --tag $Tag --yes"
if ($DryRun) { $importArgs += ' --dry-run' }
if ($Push) { $importArgs += ' --push' }
$command = "cd '$unixRoot' && $importArgs"

Write-Host ''
Write-Host "==> $importArgs" -ForegroundColor Cyan
Write-Host ''
& $bash -lc $command
$code = $LASTEXITCODE

Write-Host ''
if ($code -eq 0) {
    Write-Host 'Import finished. Next step:' -ForegroundColor Green
    Note 'pwsh -File tools\krita\build-windows.ps1'
}
else {
    Write-Host "Import failed with exit code $code." -ForegroundColor Red
}
exit $code
