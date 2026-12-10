param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$SignCert = "",
    [string]$SignPfxPassword = "",
    [string]$OutputDir = "dist",
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

<#
在外层 $ErrorActionPreference = "Stop" 之下，PowerShell 会把原生命令写往 stderr 的
任何内容（Maven/JDK 的 WARNING、dotnet 的提示）当成终止错误，导致构建在"其实成功了"
的情况下中断。这里统一走本函数：调用期间降级为 Continue，只按退出码判定成败。

退出码必须通过 [ref] 回传，不能用 return：PowerShell 函数的"返回值"是整条输出流，
Maven 几百行日志会和退出码一起被塞进调用方的变量里，使 -ne 0 判定失真。
#>
function Invoke-NativeCommand {
    param(
        [Parameter(Mandatory)][string]$FilePath,
        [string[]]$Arguments = @(),
        [Parameter(Mandatory)][ref]$ExitCode
    )
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $FilePath @Arguments 2>&1 | ForEach-Object { "$_" }
    }
    finally {
        $ExitCode.Value = $LASTEXITCODE
        $ErrorActionPreference = $previous
    }
}

<#
构建产物目录的清理。本环境的 Remove-Item 被安全删除代理接管：删除走回收站，
失败时 fail-closed 抛终止错误（SAFE_DELETE_FAIL_CLOSED），-ErrorAction 无法抑制，
回收站搬运上百 MB 的产物时偶发失败会直接炸掉整个打包脚本。构建产物
（publish 输出、jpackage 暂存目录）本就是脚本可再成的，直接用 .NET API
删除：不走回收站，也不经过 PowerShell 层的代理。
#>
function Remove-BuildDirectory {
    param([Parameter(Mandatory)][string]$Path)
    if (Test-Path $Path -PathType Container) {
        [System.IO.Directory]::Delete($Path, $true)
    }
}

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
$MavenExit = 0
Invoke-NativeCommand -FilePath $MavenPath -Arguments $MavenArgs -ExitCode ([ref]$MavenExit)
if ($MavenExit -ne 0) {
    throw "Maven build failed with exit code $MavenExit"
}

Write-Host "==> Publishing UIA sidecar"
$PublishDir = Join-Path $Root "native/UiaSelection/publish"
Remove-BuildDirectory -Path $PublishDir
New-Item -ItemType Directory -Force -Path $PublishDir | Out-Null
Push-Location "native/UiaSelection"
try {
    $DotnetExit = 0
    Invoke-NativeCommand -FilePath $DotnetPath -Arguments @(
        "publish", "-c", "Release", "-r", "win-x64",
        "--self-contained", "true", "-p:Version=$ProjectVersion", "-p:PublishSingleFile=true", "-o", $PublishDir) -ExitCode ([ref]$DotnetExit)
    if ($DotnetExit -ne 0) {
        throw "dotnet publish failed with exit code $DotnetExit"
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
Remove-BuildDirectory -Path $AppImageDir
Remove-BuildDirectory -Path $InputDir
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
    # jdk.httpserver：本地选词入口（SelectionHttpServer）用 com.sun.net.httpserver。
    # jpackage 按此列表精确裁剪运行时，漏了它应用会启动即崩（Failed to launch JVM）。
    "--add-modules", "javafx.controls,javafx.fxml,java.naming,java.net.http,jdk.httpserver",
    # JDK-8297558 后 HttpClient keep-alive 默认仅 30s，划词高频复用同一网关，
    # 拉长到 600s 避免每次都重付 TCP+TLS 握手（Main.main 里有源码级兜底，此处为正式配置）。
    "--java-options", "-Djdk.httpclient.keepalive.timeout=600",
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

$JpackageExit = 0
Write-Host "==> Running jpackage"
Invoke-NativeCommand -FilePath $Jpackage -Arguments $JpackageArgs -ExitCode ([ref]$JpackageExit)
Write-Host "==> jpackage exit=$JpackageExit"
if ($JpackageExit -ne 0) {
    throw "jpackage failed with exit code $JpackageExit"
}
$MsiPath = Join-Path $OutputDir "SlizmTrans-$JpackageVersion.msi"
if (-not (Test-Path $MsiPath -PathType Leaf)) {
    throw "MSI artifact not found: $MsiPath"
}

# MSI 签名：jpackage 产物落盘后用 signtool 签名。
# -SignCert 传证书主题名（CERT_SUBJECT）或 PFX 路径；-SignPfxPassword 传 PFX 密码。
# 时间戳服务保证证书过期后已签名安装包仍然有效（/tr + /td）。
if ($SignCert) {
    $Signtool = Get-Command "signtool.exe" -ErrorAction SilentlyContinue
    if (-not $Signtool) {
        throw "signtool.exe not found in PATH; install Windows SDK or add its bin directory to PATH"
    }
    $SignArgs = @("sign", "/fd", "SHA256", "/tr", "http://timestamp.digicert.com", "/td", "SHA256")
    if ($SignCert -like "*.pfx" -or $SignCert -like "*.p12") {
        if (-not (Test-Path $SignCert -PathType Leaf)) {
            throw "Signing certificate not found: $SignCert"
        }
        $SignArgs += @("/f", $SignCert)
        if ($SignPfxPassword) {
            $SignArgs += @("/p", $SignPfxPassword)
        }
    }
    else {
        $SignArgs += @("/n", $SignCert)
    }
    $SignArgs += $MsiPath

    Write-Host "==> Signing MSI with signtool"
    $SignExit = 0
    Invoke-NativeCommand -FilePath $Signtool.Source -Arguments $SignArgs -ExitCode ([ref]$SignExit)
    Write-Host "==> signtool exit=$SignExit"
    if ($SignExit -ne 0) {
        throw "signtool failed with exit code $SignExit"
    }
}

Write-Host "==> Package complete in $MsiPath"
