$zip = "C:\Users\Admin\ZoomCam\.tools\gradle-8.9-bin.zip"
$url = "https://services.gradle.org/distributions/gradle-8.9-bin.zip"
for ($i=0; $i -lt 20; $i++) {
  $ok = $false
  if (Test-Path $zip) {
    $null = tar -tf $zip 2>$null
    if ($LASTEXITCODE -eq 0) { $ok = $true }
  }
  if ($ok) { "archive complete"; break }
  $size = 0
  if (Test-Path $zip) { $size = (Get-Item $zip).Length }
  "attempt $i, size=$size"
  curl.exe -L --ssl-no-revoke -C - -o $zip --retry 5 --retry-delay 3 --max-time 300 $url 2>&1 | Select-Object -Last 1
  Start-Sleep -Seconds 2
}
"final size: " + (Get-Item $zip).Length
tar -tf $zip 2>&1 | Select-Object -First 2
