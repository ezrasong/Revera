param(
    [ValidateSet('revera', 'apple', 'luna', 'spotify')]
    [string[]]$Identity = @('revera', 'apple', 'luna'),
    [string]$VersionName = '1.1.0-originos.1',
    [int]$VersionCode = 100106,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../artifacts')
)

$ErrorActionPreference = 'Stop'
foreach ($name in @('MYSPOTI_KEYSTORE', 'MYSPOTI_KEYSTORE_PASSWORD', 'MYSPOTI_KEY_ALIAS', 'MYSPOTI_KEY_PASSWORD')) {
    if (-not [Environment]::GetEnvironmentVariable($name)) {
        throw "Set $name in the build environment."
    }
}
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
$buildTools = Join-Path $sdk 'build-tools/37.0.0'
$aapt = Join-Path $buildTools 'aapt2.exe'
$signer = Join-Path $buildTools 'apksigner.bat'
if (!(Test-Path -LiteralPath $aapt) -or !(Test-Path -LiteralPath $signer)) {
    throw 'Install Android SDK build-tools 37.0.0.'
}
$output = (New-Item -ItemType Directory -Path $OutputDirectory -Force).FullName
$packages = @{ revera = 'app.revera.dev'; apple = 'com.apple.android.music'; luna = 'com.luna.music'; spotify = 'com.spotify.music' }

Push-Location (Join-Path $PSScriptRoot '../base')
try {
    foreach ($profile in $Identity) {
        $gradleArgs = @(':app:assembleRelease', "-PappVersionName=$VersionName",
            "-PappVersionCode=$VersionCode", "-PoriginOsIdentity=$profile", '-Pabis=arm64-v8a',
            '-Pkotlin.daemon.jvmargs=-Xmx4096m')
        & .\gradlew.bat @gradleArgs
        if ($LASTEXITCODE -ne 0) { throw "Build failed for $profile." }

        $source = 'app/build/outputs/apk/release/app-release.apk'
        $badging = (& $aapt dump badging $source) -join [Environment]::NewLine
        $package = [regex]::Escape($packages[$profile])
        if ($LASTEXITCODE -ne 0 -or $badging -notmatch "(?m)^package: name='$package'" -or
            $badging -notmatch "(?m)^native-code: 'arm64-v8a'\r?$") {
            throw "Package ID or ABI did not match for $profile."
        }
        & $signer verify --verbose --print-certs $source
        if ($LASTEXITCODE -ne 0) { throw "Signature verification failed for $profile." }

        $name = if ($profile -eq 'spotify') { 'Spotify-ReVanced-arm64.apk' } else { "Revera-$profile-arm64.apk" }
        $apk = Join-Path $output $name
        Copy-Item -LiteralPath $source -Destination $apk
        $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $name" | Set-Content -LiteralPath "$apk.sha256" -Encoding ascii
        Write-Output "$name $hash"
    }
} finally {
    Pop-Location
}
