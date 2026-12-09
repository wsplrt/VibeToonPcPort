# VibeToon: локальная сборка под Windows (PowerShell 5.1+)
#
#   powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1
#
# Требуется: Visual Studio 2022 (Desktop C++ / MSVC) или Build Tools, CMake >= 3.21.
# Git не обязателен: ImGui и GLFW скачивает CMake (FetchContent).
# Сборка занимает 1-3 минуты и не требует ни KDE, ни Qt, ни Python.

[CmdletBinding()]
param(
    [string]$BuildDir = "build",
    [string]$Config = "Release",
    [switch]$SkipTests,
    [switch]$KeepStage
)

$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)

function Write-Step($text) { Write-Host "==> $text" -ForegroundColor Cyan }

# --- 1. CMake -----------------------------------------------------------------
$cmake = Get-Command cmake -ErrorAction SilentlyContinue
if (-not $cmake) {
    throw "CMake не найден в PATH. Установи CMake >= 3.21 (winget install Kitware.CMake) и открой новый терминал."
}
Write-Step "CMake: $((& cmake --version | Select-Object -First 1))"

# --- 2. Конфигурация ----------------------------------------------------------
Write-Step "конфигурация в $BuildDir"
& cmake -S . -B $BuildDir -A x64 -DCMAKE_BUILD_TYPE=$Config -DVIBETOON_BUILD_TESTS=ON
if ($LASTEXITCODE -ne 0) { throw "конфигурация CMake провалилась" }

# --- 3. Сборка ----------------------------------------------------------------
Write-Step "сборка VibeToon.exe"
& cmake --build $BuildDir --config $Config --parallel
if ($LASTEXITCODE -ne 0) { throw "сборка провалилась" }

$exe = Get-ChildItem -Path $BuildDir -Filter "VibeToon.exe" -Recurse | Select-Object -First 1
if (-not $exe) { throw "VibeToon.exe не найден после сборки" }
Write-Step "готово: $($exe.FullName) ($([math]::Round($exe.Length / 1MB, 2)) МБ)"

# --- 4. Тесты ядра ------------------------------------------------------------
if (-not $SkipTests) {
    $tests = Get-ChildItem -Path $BuildDir -Filter "vibetoon_tests.exe" -Recurse | Select-Object -First 1
    if ($tests) {
        Write-Step "тесты ядра"
        & $tests.FullName
        if ($LASTEXITCODE -ne 0) { throw "тесты ядра провалились" }
    } else {
        Write-Warning "vibetoon_tests.exe не найден, тесты пропущены"
    }
}

# --- 5. Портативный архив -----------------------------------------------------
Write-Step "упаковка портативного архива"
$stage = Join-Path $env:TEMP "VibeToon-windows-x64"
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stage | Out-Null

Copy-Item $exe.FullName $stage
Copy-Item (Join-Path $exe.Directory.FullName "resources") $stage -Recurse -Force
Copy-Item "vibetoon-branding\vibetoon.ico" $stage
Copy-Item "LICENSE" $stage
Copy-Item "THIRD_PARTY_NOTICES.md" $stage
Copy-Item "README.md" $stage

$zip = Join-Path (Get-Location) "VibeToon-windows-x64.zip"
if (Test-Path $zip) { Remove-Item $zip -Force }
Compress-Archive -Path (Join-Path $stage "*") -DestinationPath $zip -CompressionLevel Optimal

$hash = (Get-FileHash $zip -Algorithm SHA256).Hash
$size = [math]::Round((Get-Item $zip).Length / 1MB, 2)

Write-Host ""
Write-Host "Архив:  $zip" -ForegroundColor Green
Write-Host "Размер: $size МБ"
Write-Host "SHA256: $hash"
Write-Host ""
Write-Host "Запуск: $stage\VibeToon.exe"
Write-Host "        или распакуй $zip в любую папку и запусти VibeToon.exe (окно 1600x950)."

if (-not $KeepStage) {
    Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
}
