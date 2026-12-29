# Installs the built installer, uses the app like a person would (tests/desktop.py), and removes it again.
$ErrorActionPreference = "Stop"
$setup = Get-ChildItem out\*-setup.exe | Select-Object -First 1
$p = Start-Process $setup.FullName "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /LOG=$env:RUNNER_TEMP\setup.log" -PassThru -Wait
if ($p.ExitCode -ne 0) { Get-Content "$env:RUNNER_TEMP\setup.log"; throw "the installer failed: $($p.ExitCode)" }
$app = "$env:LOCALAPPDATA\Programs\Openfy"
if (-not (Test-Path "$app\Openfy.exe")) { $app = "$env:ProgramFiles\Openfy" }
$env:PYTHONUTF8 = "1"
python tests\desktop.py out\tour.jar shots "$app\Openfy.exe"
if ($LASTEXITCODE -ne 0) { throw "the app didn't do everything" }
$p = Start-Process "$app\unins000.exe" "/VERYSILENT /SUPPRESSMSGBOXES" -PassThru -Wait
if ($p.ExitCode -ne 0) { throw "removing it failed" }
Write-Host "Installed, used and removed."
exit 0
