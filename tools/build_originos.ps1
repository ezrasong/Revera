param(
    [ValidateSet('revera', 'apple', 'luna', 'spotify')]
    [string[]]$Identity = @('revera', 'apple', 'luna'),
    [string]$VersionName = '1.1.0-originos.1',
    [int]$VersionCode = 100106,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../artifacts'),
    [string]$UpdateDevice,
    [string]$PublishTo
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

if ($PublishTo) {
    if ($Identity.Count -ne 1 -or $Identity[0] -ne 'spotify') {
        throw 'Select -Identity spotify when publishing to the personal feed.'
    }
    $PublishTo = (Resolve-Path -LiteralPath $PublishTo).Path
    $feed = Get-Content -LiteralPath (Join-Path $PublishTo 'feed.json') -Raw | ConvertFrom-Json
    $manifestPath = Join-Path $PublishTo 'latest.json'
    $previousCode = if (Test-Path -LiteralPath $manifestPath) {
        (Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json).versionCode
    } else { 0 }
}

if ($UpdateDevice) {
    if ($Identity.Count -ne 1) { throw 'Select one installed identity with -Identity when using -UpdateDevice.' }
    $adb = Join-Path $sdk 'platform-tools/adb.exe'
    if (!(Test-Path -LiteralPath $adb)) { $adb = (Get-Command adb.exe).Source }
    $devicePackage = $packages[$Identity[0]]

    function Get-DeviceVersionCode {
        $packageInfo = (& $adb -s $UpdateDevice shell dumpsys package $devicePackage) -join " "
        if ($LASTEXITCODE -ne 0) { throw "Could not query $devicePackage on $UpdateDevice." }
        $installed = [regex]::Match($packageInfo, '\bversionCode=(\d+)\b')
        if (!$installed.Success) { throw "$devicePackage is not installed on $UpdateDevice." }
        return [int]$installed.Groups[1].Value
    }

    $installedVersionCode = Get-DeviceVersionCode
    if (!$PSBoundParameters.ContainsKey('VersionCode')) {
        $VersionCode = [Math]::Max($VersionCode, $installedVersionCode + 1)
    }
    if ($VersionCode -le $installedVersionCode) {
        throw "VersionCode must be higher than the installed version ($installedVersionCode)."
    }
}

if ($PublishTo) {
    if (!$PSBoundParameters.ContainsKey('VersionCode')) {
        $VersionCode = [Math]::Max($VersionCode, $previousCode + 1)
    }
    if ($VersionCode -le $previousCode) { throw "VersionCode must exceed the feed version ($previousCode)." }
}

Push-Location (Join-Path $PSScriptRoot '../base')
try {
    foreach ($profile in $Identity) {
        $gradleArgs = @(':app:assembleRelease', "-PappVersionName=$VersionName",
            "-PappVersionCode=$VersionCode", "-PoriginOsIdentity=$profile", '-Pabis=arm64-v8a',
            '-Pkotlin.daemon.jvmargs=-Xmx4096m')
        if ($PublishTo) {
            $env:ORG_GRADLE_PROJECT_personalUpdateUrl = $feed.url
            $env:ORG_GRADLE_PROJECT_personalUpdateCertificate = $feed.certificate
        }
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
        if ($PublishTo) {
            $publishedApk = Join-Path $PublishTo "$VersionCode.apk"
            $tempApk = Join-Path $PublishTo "$VersionCode-$PID.tmp"
            $tempManifest = Join-Path $PublishTo "latest-$PID.tmp"
            $priorManifest = Join-Path $PublishTo "previous-$PID.tmp"
            $publishLock = [IO.File]::Open((Join-Path $PublishTo 'publish.lock'), 'OpenOrCreate', 'Write', 'None')
            try {
                if (Test-Path -LiteralPath $manifestPath) {
                    $published = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
                    if ($VersionCode -le $published.versionCode) { throw 'A newer update is already published.' }
                }
                if (Test-Path -LiteralPath $publishedApk) {
                    if ((Get-FileHash -LiteralPath $publishedApk -Algorithm SHA256).Hash -ne $hash) {
                        throw "An APK with version code $VersionCode already exists."
                    }
                } else {
                    Copy-Item -LiteralPath $apk -Destination $tempApk
                    [IO.File]::Move($tempApk, $publishedApk)
                }
                $manifest = [ordered]@{
                    packageName = $packages[$profile]
                    versionName = $VersionName
                    versionCode = $VersionCode
                    sha256 = $hash
                } | ConvertTo-Json -Compress
                [IO.File]::WriteAllText($tempManifest, $manifest, [Text.UTF8Encoding]::new($false))
                if (Test-Path -LiteralPath $manifestPath) { [IO.File]::Replace($tempManifest, $manifestPath, $priorManifest) }
                else { [IO.File]::Move($tempManifest, $manifestPath) }
            } finally {
                Remove-Item -LiteralPath $tempApk,$tempManifest,$priorManifest -ErrorAction SilentlyContinue
                $publishLock.Dispose()
            }
        }
        if ($UpdateDevice) {
            & $adb -s $UpdateDevice install -r $apk
            if ((Get-DeviceVersionCode) -ne $VersionCode) { throw "In-place update failed for $devicePackage." }
            Write-Output "Updated $devicePackage to $VersionName ($VersionCode) on $UpdateDevice."
        }
    }
} finally {
    Pop-Location
}
