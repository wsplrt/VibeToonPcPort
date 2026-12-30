param(
    [switch]$RequireNative,
    [switch]$BuildNative,
    [string]$BuildDir = "out/native-env"
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$cpp = Join-Path $repo 'compose\app\src\main\cpp'

function Find-CommandPath([string]$name) {
    $command = Get-Command $name -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    return $null
}
function Report([string]$name, $value, [bool]$ok) {
    $state = if ($ok) { 'OK' } else { 'MISSING' }
    $shown = if ($null -eq $value -or $value -eq '') { '<not found>' } else { $value }
    Write-Host ("[{0}] {1}: {2}" -f $state, $name, $shown)
}

$java = Find-CommandPath 'java'; $javac = Find-CommandPath 'javac'; $git = Find-CommandPath 'git'
$gradle = Find-CommandPath 'gradle'; $cmake = Find-CommandPath 'cmake'; $gh = Find-CommandPath 'gh'
Report 'java' $java ($null -ne $java); Report 'javac' $javac ($null -ne $javac)
Report 'git' $git ($null -ne $git); Report 'gradle' $gradle ($null -ne $gradle)
Report 'cmake' $cmake ($null -ne $cmake); Report 'gh' $gh ($null -ne $gh)
if ($java) {
    cmd /c "`"$java`" -version 2>&1" | Select-Object -First 1
}
if ($git) { & $git -C $repo rev-parse --show-toplevel; & $git -C $repo status --short --branch }

$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
$vs = if (Test-Path $vswhere) {
    (& $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath).Trim()
} else { $null }
$cl = if ($vs) {
    Get-ChildItem (Join-Path $vs 'VC\Tools\MSVC') -Recurse -Filter cl.exe -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match 'Hostx64\\x64\\cl\.exe$' } | Select-Object -First 1 -ExpandProperty FullName
} else { $null }
Report 'Visual Studio installation' $vs ($null -ne $vs); Report 'MSVC cl.exe' $cl ($null -ne $cl)

$sdkRoot = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits\10\Include'
$sdk = Get-ChildItem $sdkRoot -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
$d3d11 = if ($sdk) { Join-Path $sdk.FullName 'um\d3d11.h' } else { $null }
Report 'Windows SDK' ($sdk.FullName) ($null -ne $sdk)
Report 'D3D11 headers' $d3d11 ($d3d11 -and (Test-Path $d3d11))

$gitDir = Join-Path $repo '.git'; $acl = Get-Acl $gitDir
Report '.git readable' $gitDir (Test-Path $gitDir); Write-Host ("[INFO] .git owner: {0}" -f $acl.Owner)
$nativeReady = ($null -ne $cmake -and $null -ne $cl -and $d3d11 -and (Test-Path $d3d11))
if ($RequireNative -and !$nativeReady) { throw 'Native toolchain incomplete. Install CMake and the Visual Studio C++ workload.' }
if ($BuildNative) {
    if (!$nativeReady) { throw 'BuildNative requires CMake, MSVC and Windows SDK.' }
    $out = Join-Path $repo $BuildDir
    & $cmake -S $cpp -B $out -G 'Visual Studio 17 2022' -A x64 "-DJAVA_HOME=$env:JAVA_HOME"
    & $cmake --build $out --config Release --target D3D11RendererSmoke
    & ctest --test-dir $out -C Release -R '^D3D11RendererSmoke$' --output-on-failure --no-tests=error
}
Write-Host '[INFO] Environment probe completed.'
