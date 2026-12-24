param(
    [ValidateSet("arm64-v8a", "armeabi-v7a", "x86_64")]
    [string]$Abi = "arm64-v8a",
    [switch]$Release
)

$ErrorActionPreference = "Stop"
$ndk = $env:ANDROID_NDK_HOME
if (-not $ndk) {
    $ndk = (Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory |
        Sort-Object Name -Descending | Select-Object -First 1).FullName
}
$bin = Join-Path $ndk "toolchains\llvm\prebuilt\windows-x86_64\bin"
switch ($Abi) {
    "arm64-v8a" {
        $target = "aarch64-linux-android"
        $clangPrefix = "aarch64-linux-android26-clang"
    }
    "armeabi-v7a" {
        $target = "armv7-linux-androideabi"
        $clangPrefix = "armv7a-linux-androideabi26-clang"
    }
    "x86_64" {
        $target = "x86_64-linux-android"
        $clangPrefix = "x86_64-linux-android26-clang"
    }
}
$key = $target.Replace("-", "_")
$clang = Join-Path $bin "$clangPrefix.cmd"
if (-not (Test-Path -LiteralPath $clang)) { throw "Android NDK compiler unavailable: $clang" }

# GNU rustc looks for dlltool.exe by name when linking host build scripts.
$tools = Join-Path $PSScriptRoot "target\host-tools"
New-Item -ItemType Directory -Force -Path $tools | Out-Null
Copy-Item -LiteralPath "$bin\llvm-dlltool.exe" -Destination "$tools\dlltool.exe" -Force
$env:PATH = "$tools;$env:PATH"
Set-Item "env:CC_$key" $clang
Set-Item "env:AR_$key" "$bin\llvm-ar.exe"
Set-Item "env:CARGO_TARGET_$($key.ToUpperInvariant())_LINKER" $clang
$env:CARGO_PROFILE_DEV_DEBUG = "0"
$targetDir = Join-Path $PSScriptRoot "target"

$cargoArgs = @("rustc", "--manifest-path", "$PSScriptRoot\Cargo.toml", "--lib", "--locked", "--target", $target, "--target-dir", $targetDir)
if ($Release) { $cargoArgs += "--release" }
if ($Abi -eq "arm64-v8a" -or $Abi -eq "x86_64") {
    # NDK r27 defaults to 4 KB. Align 64-bit libraries for both 4 KB and 16 KB devices.
    $cargoArgs += @("--", "-C", "link-arg=-Wl,-z,max-page-size=16384", "-C", "link-arg=-Wl,-z,common-page-size=16384")
}
& cargo @cargoArgs
if ($LASTEXITCODE -ne 0) { throw "Web adapter build failed" }

$profile = if ($Release) { "release" } else { "debug" }
$dest = Join-Path $PSScriptRoot "..\app\src\main\jniLibs\$Abi"
New-Item -ItemType Directory -Force -Path $dest | Out-Null
# Keep the symbol table in Cargo's output for debugging, outside the APK.
& "$bin\llvm-strip.exe" --strip-unneeded -o "$dest\libwhatsyap_web.so" "$targetDir\$target\$profile\libwhatsyap_web.so"
if ($LASTEXITCODE -ne 0) { throw "Web adapter packaging failed" }
