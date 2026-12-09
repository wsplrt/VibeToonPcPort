param(
    [string]$NativeDir = 'out/native/Release',
    [string]$AngleDir = 'vcpkg_installed/x64-windows'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Set-Location $root
$native = (Resolve-Path -LiteralPath $NativeDir).Path
$angle = (Resolve-Path -LiteralPath $AngleDir).Path
$inputs = [ordered]@{
    'vibetoon_native.dll' = (Join-Path $native 'vibetoon_native.dll')
    'libEGL.dll' = (Join-Path $native 'libEGL.dll')
    'libGLESv2.dll' = (Join-Path $native 'libGLESv2.dll')
    'libz.dll' = (Join-Path $angle 'bin/libz.dll')
    'LICENSE' = (Join-Path $root 'LICENSE')
    'THIRD_PARTY_NOTICES.txt' = (Join-Path $root 'THIRD_PARTY_NOTICES.txt')
    'Check-Runtime.ps1' = (Join-Path $root 'tools/windows/Check-Runtime.ps1')
    'README-RUNTIME.txt' = (Join-Path $root 'tools/windows/README-RUNTIME.txt')
    'licenses/ANGLE.txt' = (Join-Path $angle 'share/angle/copyright')
    'licenses/ANGLE-xxHash.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/angle-xxhash/LICENSE')
    'licenses/Zlib-vcpkg.txt' = (Join-Path $angle 'share/zlib/copyright')
    'licenses/Chromium.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/chromium/LICENSE')
    'licenses/Chromium-zlib.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/chromium-zlib/LICENSE')
    'licenses/PSD-SDK.txt' = (Join-Path $root 'app/src/main/cpp/third_party/psd_sdk/LICENSE')
    'licenses/JCodec.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/jcodec/LICENSE')
    'licenses/JSR305.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/jsr305/LICENSE')
    'licenses/Apache-2.0.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/apache-2.0/LICENSE')
    'licenses/Commons-Compress-NOTICE.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/commons-compress/NOTICE.txt')
    'licenses/Commons-IO-NOTICE.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/commons-io/NOTICE.txt')
    'licenses/Commons-Lang-NOTICE.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/commons-lang/NOTICE.txt')
    'licenses/Commons-Codec-NOTICE.txt' = (Join-Path $root 'desktop/src/main/resources/licenses/commons-codec/NOTICE.txt')
    'licenses/Catppuccin.txt' = (Join-Path $root 'desktop/src/main/resources/assets/catppuccin/LICENSE')
    'licenses/Tabler.txt' = (Join-Path $root 'desktop/src/main/resources/assets/tabler/LICENSE')
}
foreach ($item in $inputs.GetEnumerator()) {
    if (!(Test-Path -LiteralPath $item.Value -PathType Leaf) -or (Get-Item -LiteralPath $item.Value).Length -eq 0) { throw "Missing or empty input: $($item.Value)" }
}
# Delete only these explicitly named generated directories, avoiding stale files from previous builds.
$resourcesRoot = (Join-Path $root 'desktop/build/package-resources')
$app = (Join-Path $root 'desktop/build/compose/binaries/main/app/VibeToonPreview')
foreach ($generated in @($resourcesRoot, $app)) {
    if (Test-Path -LiteralPath $generated) { Remove-Item -LiteralPath $generated -Recurse -Force }
}
$resources = (Join-Path $resourcesRoot 'common')
New-Item -ItemType Directory -Force $resources | Out-Null
foreach ($dll in @('vibetoon_native.dll', 'libEGL.dll', 'libGLESv2.dll')) { Copy-Item -LiteralPath $inputs[$dll] -Destination (Join-Path $resources $dll) }
& .\gradlew.bat :desktop:createDistributable --no-daemon
if ($LASTEXITCODE -ne 0) { throw "createDistributable failed: $LASTEXITCODE" }
$exe = (Join-Path $app 'VibeToonPreview.exe')
if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw "Missing $exe" }
if (!(Test-Path -LiteralPath (Join-Path $app 'runtime/bin/java.dll') -PathType Leaf)) { throw 'Bundled JVM missing' }
if (!(Test-Path -LiteralPath (Join-Path $app 'runtime/bin/jawt.dll') -PathType Leaf)) { throw 'Bundled JAWT missing' }
$packagedNative = @(Get-ChildItem -LiteralPath $app -Recurse -Filter 'vibetoon_native.dll' -File)
if ($packagedNative.Count -ne 1) { throw "Expected exactly one bundled JNI DLL, found $($packagedNative.Count)" }
if ((Get-FileHash -LiteralPath $packagedNative[0].FullName -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $inputs['vibetoon_native.dll'] -Algorithm SHA256).Hash) { throw 'Bundled JNI DLL differs from input' }
foreach ($name in @('libEGL.dll', 'libGLESv2.dll', 'libz.dll', 'LICENSE', 'THIRD_PARTY_NOTICES.txt', 'Check-Runtime.ps1', 'README-RUNTIME.txt')) { Copy-Item -LiteralPath $inputs[$name] -Destination (Join-Path $app $name) -Force }
$licenses = Join-Path $app 'licenses'
New-Item -ItemType Directory -Force $licenses | Out-Null
foreach ($name in @('licenses/ANGLE.txt', 'licenses/ANGLE-xxHash.txt', 'licenses/Zlib-vcpkg.txt', 'licenses/Chromium.txt', 'licenses/Chromium-zlib.txt', 'licenses/PSD-SDK.txt', 'licenses/JCodec.txt', 'licenses/JSR305.txt', 'licenses/Apache-2.0.txt', 'licenses/Commons-Compress-NOTICE.txt', 'licenses/Commons-IO-NOTICE.txt', 'licenses/Commons-Lang-NOTICE.txt', 'licenses/Commons-Codec-NOTICE.txt', 'licenses/Catppuccin.txt', 'licenses/Tabler.txt')) {
    Copy-Item -LiteralPath $inputs[$name] -Destination (Join-Path $app $name) -Force
}
# Verify every copied top-level DLL and legal file against its source, not merely existence.
foreach ($item in $inputs.GetEnumerator()) {
    if ($item.Key -eq 'vibetoon_native.dll') { continue }
    $copied = Join-Path $app $item.Key
    if (!(Test-Path -LiteralPath $copied -PathType Leaf)) { throw "Missing copied file: $copied" }
    if ((Get-FileHash -LiteralPath $copied -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $item.Value -Algorithm SHA256).Hash) { throw "Copied file differs from input: $copied" }
}
# Sorted relative inventory verifies contents; it does not claim byte-for-byte reproducible JVM builds.
$manifest = (Join-Path $app 'SHA256SUMS.txt')
$lines = Get-ChildItem -LiteralPath $app -Recurse -File | Sort-Object FullName | ForEach-Object {
    $relative = $_.FullName.Substring($app.Length + 1).Replace('\', '/')
    "{0}  {1}" -f (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant(), $relative
}
[IO.File]::WriteAllLines($manifest, [string[]]$lines, [Text.UTF8Encoding]::new($false))
Write-Host "Experimental portable application image: $app (not a release licensing audit)"
