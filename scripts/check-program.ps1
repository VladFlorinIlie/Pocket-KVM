# Starts the finished program, waits for its window, and closes it again. Fails if it crashes or never shows one.
param([Parameter(Mandatory)][string]$Program)
$ErrorActionPreference = "Stop"
$p = Start-Process -FilePath $Program -PassThru
$title = ""
foreach ($i in 1..60) {
    Start-Sleep -Seconds 1
    # The program starts itself a second time with its own Java, so look for any of its processes
    $all = Get-Process -Name "Pocket KVM" -ErrorAction SilentlyContinue
    if (-not $all) { throw "It ended after $i seconds" }
    $title = ($all | Where-Object MainWindowTitle | Select-Object -First 1).MainWindowTitle
    if ($title) { break }
}
if (-not $title) { Stop-Process -Name "Pocket KVM" -Force; throw "No window after a minute" }
Start-Sleep -Seconds 3
if (-not (Get-Process -Name "Pocket KVM" -ErrorAction SilentlyContinue)) { throw "It ended right after showing its window" }
Stop-Process -Name "Pocket KVM" -Force
Write-Host "Window: $title"
