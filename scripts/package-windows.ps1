param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$SignCert = "",
    [string]$OutputDir = "dist"
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

Write-Host "==> Building Java app"
mvn -q clean package -DskipTests

Write-Host "==> Publishing UIA sidecar"
Push-Location "native/UiaSelection"
dotnet publish -c Release -r win-x64 --self-contained false -o "$Root/native/UiaSelection/publish"
Pop-Location

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$AppImageDir = Join-Path $OutputDir "app-image"
$InputDir = Join-Path $OutputDir "jpackage-input"
Remove-Item -Recurse -Force $AppImageDir -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force $InputDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $InputDir | Out-Null

Copy-Item "target/slizm-trans-java-0.1.0.jar" (Join-Path $InputDir "slizm-trans-java.jar")
New-Item -ItemType Directory -Force -Path (Join-Path $InputDir "native") | Out-Null
Copy-Item "native/UiaSelection/publish/UiaSelection.exe" (Join-Path $InputDir "native/UiaSelection.exe")

if (-not $JavaHome) {
    throw "JAVA_HOME is required for jpackage"
}

$Jpackage = Join-Path $JavaHome "bin/jpackage.exe"
if (-not (Test-Path $Jpackage)) {
    throw "jpackage not found: $Jpackage"
}

$JpackageArgs = @(
    "--type", "msi",
    "--name", "SlizmTrans",
    "--app-version", "0.1.0",
    "--input", $InputDir,
    "--main-jar", "slizm-trans-java.jar",
    "--main-class", "com.slizm.trans.desktop.App",
    "--dest", $OutputDir,
    "--win-menu",
    "--win-shortcut",
    "--description", "SlizmTrans selection translator"
)

if ($SignCert) {
    Write-Host "Signing is configured externally; pass signed binaries to installer pipeline as needed."
}

& $Jpackage @JpackageArgs
Write-Host "==> Package complete in $OutputDir"