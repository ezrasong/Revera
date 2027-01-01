# Run as the Windows account that owns the signing key and GitHub CLI login.
$ErrorActionPreference = 'Stop'
$name = 'Sonolyth OriginOS Publisher'
$destination = Join-Path $env:LOCALAPPDATA 'SonolythPublisher'
$python = (Get-Command python.exe).Source
$ghDirectory = Split-Path (Get-Command gh.exe).Source
$android = $env:ANDROID_HOME
$java = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Split-Path (Split-Path (Get-Command java.exe).Source) }
foreach ($file in @("$android/build-tools/37.0.0/apksigner.bat", "$android/build-tools/37.0.0/aapt2.exe",
        "$java/bin/java.exe", "$HOME/.android/revera-originos/signing.p12", "$HOME/.android/revera-originos/password.xml")) {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing prerequisite $file" }
}
if ((& gh api user --jq .login) -ne 'ezrasong') { throw 'Select the owner account in gh.' }
New-Item -ItemType Directory -Path $destination -Force | Out-Null
foreach ($script in 'publish.py', 'sign.ps1', 'run.ps1') {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $script) -Destination $destination
}
@{ python=$python; gh=$ghDirectory; android=$android; java=$java } |
    ConvertTo-Json | Set-Content -LiteralPath "$destination/config.json" -Encoding UTF8
$action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -WorkingDirectory $destination `
    -Argument ('-NoProfile -NonInteractive -WindowStyle Hidden -File "' + $destination + '\run.ps1"')
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 15)
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 12)
$owner = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$principal = New-ScheduledTaskPrincipal -UserId $owner -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Force
Start-ScheduledTask -TaskName $name
