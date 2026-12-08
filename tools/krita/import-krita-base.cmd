@echo off
rem ---------------------------------------------------------------------------
rem  VibeToon: import Krita v5.2.16 and rebrand it (Windows launcher).
rem
rem  Batch file on purpose: .cmd is not subject to PowerShell ExecutionPolicy,
rem  so it works even when unsigned .ps1 files are blocked (AllSigned, or a
rem  Mark-of-the-Web inherited from a downloaded zip).
rem
rem  Usage:  tools\krita\import-krita-base.cmd [extra importer arguments]
rem          tools\krita\import-krita-base.cmd --tag v5.2.16 --dry-run
rem  Override bash:  set VIBETOON_BASH=C:\path\to\bash.exe
rem ---------------------------------------------------------------------------
setlocal EnableExtensions

set "SCRIPT=%~dp0import-krita-base.sh"
if not exist "%SCRIPT%" (
    echo [error] Import script not found: "%SCRIPT%"
    exit /b 1
)

set "GITBASH="
if defined VIBETOON_BASH set "GITBASH=%VIBETOON_BASH%"

rem 1) Well-known Git for Windows locations.
if not defined GITBASH if exist "%ProgramFiles%\Git\bin\bash.exe" set "GITBASH=%ProgramFiles%\Git\bin\bash.exe"
if not defined GITBASH if exist "%ProgramFiles(x86)%\Git\bin\bash.exe" set "GITBASH=%ProgramFiles(x86)%\Git\bin\bash.exe"
if not defined GITBASH if exist "%LOCALAPPDATA%\Programs\Git\bin\bash.exe" set "GITBASH=%LOCALAPPDATA%\Programs\Git\bin\bash.exe"
if not defined GITBASH if exist "%USERPROFILE%\scoop\apps\git\current\bin\bash.exe" set "GITBASH=%USERPROFILE%\scoop\apps\git\current\bin\bash.exe"

rem 2) Anywhere git.exe lives (covers portable/winget/custom installs).
if not defined GITBASH (
    for /f "delims=" %%I in ('where git.exe 2^>nul') do (
        for %%J in ("%%~dpI..\bin\bash.exe") do (
            if exist "%%~fJ" if not defined GITBASH set "GITBASH=%%~fJ"
        )
    )
)

rem 3) bash.exe on PATH, skipping the WSL stub in System32 (it cannot run MSYS2 scripts here).
if not defined GITBASH (
    for /f "delims=" %%I in ('where bash.exe 2^>nul') do (
        echo %%~fI | findstr /i /c:"\System32\" >nul || if not defined GITBASH set "GITBASH=%%~fI"
    )
)

if not defined GITBASH (
    echo [error] Git Bash ^(bash.exe^) was not found.
    echo         The importer is a POSIX shell script: it needs Git for Windows ^(MSYS2^), not WSL.
    echo         Install:  winget install --id Git.Git -e
    echo         Or set VIBETOON_BASH to the full path of bash.exe and re-run.
    exit /b 3
)

set "ROOT=%~dp0..\.."
pushd "%ROOT%" || exit /b 1

echo VibeToon Krita import
echo     repo : %CD%
echo     bash : %GITBASH%
echo.

rem Defaults first, so extra arguments can override them.
set "IMPORT_ARGS=--tag v5.2.16 --yes %*"

"%GITBASH%" tools/krita/import-krita-base.sh %IMPORT_ARGS%
set "CODE=%ERRORLEVEL%"

popd
echo.
if "%CODE%"=="0" (
    echo Import finished. Next step:
    echo     powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1
) else (
    echo Import failed with exit code %CODE%.
)
exit /b %CODE%
