param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$SignCert = "",
    [string]$OutputDir = "dist",
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

[xml]$Pom = Get-Content (Join-Path $Root "pom.xml")
$ProjectVersion = [string]$Pom.project.version
if ([string]::IsNullOrWhiteSpace($ProjectVersion)) {
    throw "Unable to read project version from pom.xml"
}
$JpackageVersion = ($ProjectVersion -replace "[^0-9.]", "").Trim(".")
if ([string]::IsNullOrWhiteSpace($JpackageVersion)) {
    throw "Project version '$ProjectVersion' is not valid for jpackage"
}

$MavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
if ($MavenCommand) {
    $MavenPath = $MavenCommand.Source
}
else {
    $MavenPath = Join-Path $env:USERPROFILE "Tools/apache-maven-3.9.16/bin/mvn.cmd"
    if (-not (Test-Path $MavenPath -PathType Leaf)) {
        throw "mvn is required and must be available on PATH or installed at $MavenPath"
    }
}

$DotnetCommand = Get-Command dotnet -ErrorAction SilentlyContinue
if ($DotnetCommand) {
    $DotnetPath = $DotnetCommand.Source
}
else {
    $DotnetPath = Join-Path ${env:ProgramFiles} "dotnet/dotnet.exe"
    if (-not (Test-Path $DotnetPath -PathType Leaf)) {
        throw "dotnet is required and must be available on PATH or installed under $env:ProgramFiles\\dotnet"
    }
}

if (-not $env:DOTNET_ROOT) {
    $env:DOTNET_ROOT = Split-Path -Parent $DotnetPath
}

Write-Host "==> Building Java app"
$MavenArgs = @("-q", "clean", "package")
if ($SkipTests) {
    $MavenArgs += "-DskipTests"
}
& $MavenPath @MavenArgs
if ($LASTEXITCODE -ne 0) {
    throw "Maven build failed with exit code $LASTEXITCODE"
}

Write-Host "==> Publishing UIA sidecar"
$PublishDir = Join-Path $Root "native/UiaSelection/publish"
Remove-Item -Recurse -Force $PublishDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $PublishDir | Out-Null
Push-Location "native/UiaSelection"
try {
    & $DotnetPath publish -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -o $PublishDir
    if ($LASTEXITCODE -ne 0) {
        throw "dotnet publish failed with exit code $LASTEXITCODE"
    }
}
finally {
    Pop-Location
}

$PublishedSidecar = Join-Path $PublishDir "UiaSelection.exe"
if (-not (Test-Path $PublishedSidecar -PathType Leaf)) {
    throw "Published UIA sidecar not found: $PublishedSidecar"
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$AppImageDir = Join-Path $OutputDir "app-image"
$InputDir = Join-Path $OutputDir "jpackage-input"
Remove-Item -Recurse -Force $AppImageDir -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force $InputDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $InputDir | Out-Null

$JarPath = Join-Path $Root "target/slizm-trans-java-$ProjectVersion.jar"
if (-not (Test-Path $JarPath -PathType Leaf)) {
    throw "Packaged Java artifact not found: $JarPath"
}
Copy-Item $JarPath (Join-Path $InputDir "slizm-trans-java.jar")
$RuntimeLibDir = "target/lib"
if (-not (Test-Path $RuntimeLibDir)) {
    throw "Runtime dependency directory not found: $RuntimeLibDir"
}
Copy-Item (Join-Path $RuntimeLibDir "*.jar") $InputDir -Force
$JavaFxModulePath = Join-Path $Root "target/javafx-modules"
New-Item -ItemType Directory -Force -Path $JavaFxModulePath | Out-Null
Copy-Item (Join-Path $RuntimeLibDir "javafx-*-win.jar") $JavaFxModulePath -Force
New-Item -ItemType Directory -Force -Path (Join-Path $InputDir "native") | Out-Null
$StagedSidecar = Join-Path $InputDir "native/UiaSelection.exe"
Copy-Item $PublishedSidecar $StagedSidecar -Force
$PublishedHash = (Get-FileHash -Algorithm SHA256 -Path $PublishedSidecar).Hash
$StagedHash = (Get-FileHash -Algorithm SHA256 -Path $StagedSidecar).Hash
if ($PublishedHash -ne $StagedHash) {
    throw "Staged UIA sidecar hash does not match publish output"
}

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
    "--app-version", $JpackageVersion,
    "--input", $InputDir,
    "--main-jar", "slizm-trans-java.jar",
    "--main-class", "com.slizm.trans.desktop.Main",
    "--module-path", $JavaFxModulePath,
    "--add-modules", "javafx.controls,javafx.fxml,java.naming,java.net.http",
    "--dest", $OutputDir,
    "--win-menu",
    "--win-shortcut",
    "--description", "SlizmTrans selection translator"
)

# 应用图标（桌面快捷方式 / 开始菜单 / 任务栏）。用 scripts/IconGen.java 重新生成。
$IconPath = Join-Path $Root "src/main/resources/icons/app.ico"
if (Test-Path $IconPath -PathType Leaf) {
    $JpackageArgs += @("--icon", $IconPath)
}
else {
    Write-Warning "Icon not found at $IconPath; packaging with default icon"
}

if ($SignCert) {
    Write-Host "Signing is configured externally; pass signed binaries to installer pipeline as needed."
}

& $Jpackage @JpackageArgs
if ($LASTEXITCODE -ne 0) {
    throw "jpackage failed with exit code $LASTEXITCODE"
}
$MsiPath = Join-Path $OutputDir "SlizmTrans-$JpackageVersion.msi"
if (-not (Test-Path $MsiPath -PathType Leaf)) {
    throw "MSI artifact not found: $MsiPath"
}
Write-Host "==> Package complete in $MsiPath"
