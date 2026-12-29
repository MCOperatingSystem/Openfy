# Makes out\openfy-VERSION-windows-setup.exe from out\lib (gradle -PnoAndroid :desktop:stage), or
# out\openfy-VERSION-windows-arm64-setup.exe on a PC with an ARM processor: jpackage makes the program
# with its own Java inside, Inno Setup its installer. Needs a JDK 17 or newer in JAVA_HOME.
param([Parameter(Mandatory)][string]$Version)
$ErrorActionPreference = "Stop"
$arm = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture -eq "Arm64"
Set-Location (Resolve-Path "$PSScriptRoot\..\..")
New-Item -ItemType Directory -Force build-win | Out-Null

python -m pip install --disable-pip-version-check pillow
& "$env:JAVA_HOME\bin\java.exe" -cp "out\lib\*" org.mcos.openfy.MainKt --icon build-win\openfy.png 256
python -c "from PIL import Image; Image.open('build-win/openfy.png').save('build-win/openfy.ico')"
if ($LASTEXITCODE -ne 0) { throw "making the icon failed" }

& "$env:JAVA_HOME\bin\jpackage.exe" --type app-image --name Openfy --dest dist `
  --app-version $Version --vendor "MC OS" --input out\lib --main-jar openfy.jar --main-class org.mcos.openfy.MainKt `
  --java-options "-Xmx700m" --icon build-win\openfy.ico `
  --add-modules ALL-MODULE-PATH --jlink-options "--strip-debug --no-header-files --no-man-pages"
if ($LASTEXITCODE -ne 0) { throw "jpackage failed" }
Copy-Item LICENSE dist\Openfy\LICENSE.txt

if ($env:MCOS_SIGN) { & $env:MCOS_SIGN "dist\Openfy" }
$iscc = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe"
if (-not (Test-Path $iscc)) { choco install innosetup -y --no-progress }
$for = if ($arm) { "/DArm64" } else { "/DX64" }
$sign = if ($env:MCOS_ISCC) { @("/DSign", $env:MCOS_ISCC) } else { @() }
& $iscc @sign /Q "/DAppVersion=$Version" $for packaging\windows\app.iss
if ($LASTEXITCODE -ne 0) { throw "Inno Setup failed" }
Get-ChildItem out\*.exe
