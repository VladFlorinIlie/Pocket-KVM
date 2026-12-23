# Checks that the finished program can load its machine code, starts it, waits for its window, and closes it again. Fails if it crashes or never shows one.
param([Parameter(Mandatory)][string]$Program)
$ErrorActionPreference = "Stop"
# Unsigned is fine, but a signature that doesn't fit makes Windows think of a tampered program
$signature = (Get-AuthenticodeSignature $Program).Status
if ($signature -notin "NotSigned", "Valid") { throw "The signature of the program is broken: $signature" }

# A missing library would show only with the first picture or sound
$check = Start-Process -FilePath $Program -ArgumentList "--check-natives" -PassThru
if (-not $check.WaitForExit(60000)) { Stop-Process -Name "Pocket KVM" -Force; throw "The check of the machine code hangs" }
if ($check.ExitCode -ne 0) { throw "Not all machine code loads ($($check.ExitCode))" }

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
