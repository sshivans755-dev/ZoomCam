$ErrorActionPreference = 'Stop'
$log = "C:\Users\Admin\ZoomCam\build-log.txt"
function Log($m) { "$(Get-Date -Format 'HH:mm:ss') $m" | Add-Content -Path $log }
Set-Content -Path $log -Value "setup started"

# --- 1. JDK (downloaded separately to .tools\jdk17) ---
$java = "C:\Users\Admin\ZoomCam\.tools\jdk17\bin\java.exe"
if (-not (Test-Path $java)) { throw "JDK missing at $java" }
$env:JAVA_HOME = "C:\Users\Admin\ZoomCam\.tools\jdk17"
Log "JAVA_HOME=$env:JAVA_HOME"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

# --- 2. Android command-line tools + SDK packages ---
$sdkRoot = "$env:LOCALAPPDATA\Android\Sdk"
$sdkManager = Join-Path $sdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $sdkManager)) {
    Log "downloading command line tools"
    New-Item -ItemType Directory -Force -Path $sdkRoot | Out-Null
    $zip = "$env:TEMP\cmdline-tools.zip"
    curl.exe -L --ssl-no-revoke --retry 3 -o $zip "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip"
    if (-not (Test-Path $zip)) { throw "cmdline-tools download failed" }
    Expand-Archive -Path $zip -DestinationPath "$sdkRoot\cmdline-tools\dl" -Force
    $inner = Get-ChildItem "$sdkRoot\cmdline-tools\dl" | Select-Object -First 1
    Move-Item $inner.FullName "$sdkRoot\cmdline-tools\latest"
    Remove-Item $zip -Recurse -Force -ErrorAction SilentlyContinue
    Log "cmdline-tools installed"
}
Log "accepting licenses"
("y`n" * 60) | & $sdkManager --sdk_root="$sdkRoot" --licenses | Out-Null
Log "installing sdk packages"
& $sdkManager --sdk_root="$sdkRoot" "platform-tools" "platforms;android-35" "build-tools;35.0.0" | Add-Content $log
Log "sdk packages done"

# --- 3. local.properties ---
$sdkDir = $sdkRoot.Replace('\', '\\').Replace(':', '\:')
Set-Content -Path 'C:\Users\Admin\ZoomCam\local.properties' -Value "sdk.dir=$sdkDir"

# --- 4. Build ---
Log "starting gradle assembleDebug"
Push-Location C:\Users\Admin\ZoomCam
& .\gradlew.bat assembleDebug --console=plain 2>&1 | Add-Content $log
$code = $LASTEXITCODE
Pop-Location
Log "gradle exit code: $code"
Log "DONE"
