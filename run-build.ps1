$ErrorActionPreference = 'Stop'
$log = "C:\Users\Admin\ZoomCam\build-log.txt"
function Log($m) { "$(Get-Date -Format 'HH:mm:ss') $m" | Add-Content -Path $log }
$env:JAVA_HOME = "C:\Users\Admin\ZoomCam\.tools\jdk17"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Log "starting gradle assembleDebug (JAVA_HOME=$env:JAVA_HOME)"
Push-Location C:\Users\Admin\ZoomCam
& .\gradlew.bat assembleDebug --console=plain 2>&1 | Add-Content $log
$code = $LASTEXITCODE
Pop-Location
Log "gradle exit code: $code"
Log "DONE"
