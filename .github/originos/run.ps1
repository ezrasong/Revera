$ErrorActionPreference = 'Stop'
$config = Get-Content -LiteralPath "$PSScriptRoot/config.json" -Raw | ConvertFrom-Json
$env:JAVA_HOME = $config.java
$env:ANDROID_HOME = $config.android
$env:Path = $config.gh + ';' + $env:Path
$env:GH_PROMPT_DISABLED = '1'
& $config.python -I -B "$PSScriptRoot/publish.py" *> "$PSScriptRoot/last-run.log"
exit $LASTEXITCODE
