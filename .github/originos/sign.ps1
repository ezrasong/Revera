# Run from the owner's installed copy. Never execute scripts from a downloaded artifact.
param(
    [Parameter(Mandatory)][string]$Candidate,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [Parameter(Mandatory)][ValidateRange(16, 1000000)][int]$Build
)
$ErrorActionPreference = 'Stop'
$tools = Join-Path $env:ANDROID_HOME 'build-tools/37.0.0'
$signer = Join-Path $tools 'apksigner.bat'
$keys = Join-Path $HOME '.android/revera-originos'
$expected = '0f1c4196881ae30258c86d1e89c188afea8eba1dde50668cb767aea0e574f021'
$code = 100105 + $Build
function Assert-OriginOsPackage([string]$Apk) {
    $badging = & "$tools/aapt2.exe" dump badging $Apk
    $prefix = "package: name='com.spotify.music' versionCode='$code' versionName='1.1.0-originos.$Build'"
    if ($LASTEXITCODE -ne 0 -or !$badging[0].StartsWith($prefix) -or
        $badging -cnotcontains "native-code: 'arm64-v8a'") {
        throw 'Wrong package, version or architecture.'
    }
}

Assert-OriginOsPackage $Candidate
& $signer verify $Candidate
if ($LASTEXITCODE -ne 0) { throw 'Invalid staging APK signature.' }

$name = 'Spotify-OriginOS-arm64.apk'
$apk = Join-Path $OutputDirectory $name
$credential = Import-Clixml -LiteralPath (Join-Path $keys 'password.xml')
if ($credential -is [System.Security.SecureString]) {
    $credential = New-Object System.Management.Automation.PSCredential('originos', $credential)
}
try {
    $env:ORIGINOS_SIGN_PASS = $credential.GetNetworkCredential().Password
    & $signer sign --ks "$keys/signing.p12" --ks-key-alias revera-personal --ks-pass env:ORIGINOS_SIGN_PASS --key-pass env:ORIGINOS_SIGN_PASS --v4-signing-enabled false --out $apk $Candidate
    if ($LASTEXITCODE -ne 0) { throw 'Could not sign the update.' }
} finally {
    Remove-Item Env:ORIGINOS_SIGN_PASS -ErrorAction SilentlyContinue
}
Assert-OriginOsPackage $apk
$certs = & $signer verify --verbose --print-certs $apk
if ($LASTEXITCODE -ne 0 -or $certs -notcontains 'Number of signers: 1' -or
    !($certs -match "certificate SHA-256 digest: $expected$")) {
    throw 'Signed APK did not verify with the existing release certificate.'
}
$hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $name" | Set-Content -LiteralPath "$apk.sha256" -Encoding ascii
Write-Output "Verified $name build $Build ($code) SHA256 $hash"
