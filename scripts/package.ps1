# 起源图文编辑器 · 打包脚本（便携版 EXE 文件夹 + 安装包 Setup EXE）
# 用法： powershell -ExecutionPolicy Bypass -File scripts\package.ps1 [-SkipBuild] [-SkipInstaller] [-SkipZip]
param([switch]$SkipBuild, [switch]$SkipInstaller, [switch]$SkipZip)
$ErrorActionPreference = "Stop"
function Invoke-Capture([string]$Exe, [string[]]$ArgList) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try { $out = & $Exe @ArgList 2>&1 | Out-String } finally { $ErrorActionPreference = $prev }
    return $out
}
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

if (-not $SkipBuild) {
    & (Join-Path $PSScriptRoot "build.ps1")
    if ($LASTEXITCODE -ne 0) { throw "构建失败" }
}

function Find-Jdk21 {
    $cands = @()
    if ($env:JAVA_HOME) { $cands += $env:JAVA_HOME }
    $cands += "C:\Program Files\Microsoft\jdk-21.0.3.9-hotspot"
    foreach ($base in @("C:\Program Files\Eclipse Adoptium", "C:\Program Files\Java", "C:\Program Files\Microsoft")) {
        if (Test-Path $base) { Get-ChildItem $base -Directory -ErrorAction SilentlyContinue | ForEach-Object { $cands += $_.FullName } }
    }
    foreach ($c in $cands) {
        if (-not $c) { continue }
        if ((Test-Path (Join-Path $c "bin\jpackage.exe")) -and (Test-Path (Join-Path $c "bin\jlink.exe"))) {
            $ver = Invoke-Capture (Join-Path $c "bin\java.exe") @("-version")
            if ($ver -match '"21[\.\s"]' -or $ver -match 'openjdk 21') { return $c }
        }
    }
    throw "未找到带 jpackage 的 JDK 21"
}
$jdk = Find-Jdk21
$jpackage = Join-Path $jdk "bin\jpackage.exe"
Write-Host "使用 JDK：$jdk"

# 版本号统一从 pom.xml 读取，避免打包脚本与工程版本不一致
[xml]$pomXml = Get-Content (Join-Path $Root "pom.xml") -Encoding UTF8
$Version = [string]$pomXml.project.version
if (-not $Version) { throw "无法从 pom.xml 读取版本号" }
Write-Host "版本：$Version"
$Modules = "java.base,java.datatransfer,java.desktop,java.logging,java.xml,java.prefs,java.net.http,java.scripting,java.naming,jdk.jsobject,jdk.unsupported,jdk.zipfs,jdk.charsets,jdk.xml.dom,jdk.crypto.ec,jdk.localedata,jdk.security.auth"

# 1) 准备 jpackage 输入目录：主 jar + lib/（仅保留 Windows 版 JavaFX 与运行所需依赖）
$stageDir = "target\jpackage-input"
if (Test-Path $stageDir) { Remove-Item $stageDir -Recurse -Force }
New-Item -ItemType Directory -Path "$stageDir\lib" -Force | Out-Null
Copy-Item "target\GenesisEditor-$Version.jar" "$stageDir\" -Force
Get-ChildItem "target\lib\*.jar" | Where-Object { -not ($_.Name -like 'javafx-*' -and $_.Name -notlike '*-win.jar') } | ForEach-Object { Copy-Item $_.FullName "$stageDir\lib\" -Force }
Write-Host "打包输入：$stageDir（$((Get-ChildItem "$stageDir\lib\*.jar").Count) 个依赖 jar）"

$common = @(
    "--name", "GenesisEditor",
    "--app-version", $Version,
    "--vendor", "Genesis 起源智能车队",
    "--description", "起源图文编辑器 —— 微信公众号图文可视化排版",
    "--input", $stageDir,
    "--main-jar", "GenesisEditor-$Version.jar",
    "--main-class", "cn.genesis.editor.Launcher",
    "--icon", "packaging\icon\genesis.ico",
    "--java-options", "-Dfile.encoding=UTF-8",
    "--java-options", "-Dcom.sun.webkit.useHTTP2Loader=false",
    "--add-modules", $Modules
)

# 2) 便携版（app-image）：GenesisEditor-Portable\GenesisEditor.exe
$destImg = "target\jpackage"
if (Test-Path $destImg) { Remove-Item $destImg -Recurse -Force }
Write-Host "生成便携版 ..."
$ErrorActionPreference = "Continue"
& $jpackage @common --type app-image --dest $destImg
$code = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($code -ne 0) { throw "jpackage app-image 失败" }
if (Test-Path "GenesisEditor-Portable") { Remove-Item "GenesisEditor-Portable" -Recurse -Force }
Copy-Item "$destImg\GenesisEditor" "GenesisEditor-Portable" -Recurse -Force
if (-not (Test-Path "GenesisEditor-Portable\GenesisEditor.exe")) { throw "便携版生成失败：未找到 GenesisEditor.exe" }
Write-Host "便携版已生成：GenesisEditor-Portable\GenesisEditor.exe"

# 3) 便携版压缩包
if (-not $SkipZip) {
    New-Item -ItemType Directory -Path "dist" -Force | Out-Null
    $zip = "dist\GenesisEditor-Portable-$Version-win-x64.zip"
    if (Test-Path $zip) { Remove-Item $zip -Force }
    Write-Host "压缩便携版 ..."
    Compress-Archive -Path "GenesisEditor-Portable" -DestinationPath $zip -CompressionLevel Optimal
    Write-Host "已生成：$zip"
}

# 4) 安装包（需要 WiX 3.x 的 candle.exe / light.exe）
if (-not $SkipInstaller) {
    $wix = Join-Path $Root ".toolchain\wix"
    if (-not (Test-Path (Join-Path $wix "candle.exe"))) {
        $zipPath = Join-Path $Root ".toolchain\wix.zip"
        # 固定下载地址与 SHA-256 校验值：下载后先校验摘要，不一致直接丢弃，避免被替换的压缩包进入安装包构建
        $wixSources = @(
            @{ Url = "https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip"; Sha256 = "6ac824e1642d6f7277d0ed7ea09411a508f6116ba6fae0aa5f2c7daa2ff43d31" },
            @{ Url = "https://github.com/wixtoolset/wix3/releases/download/wix3112rtm/wix311-binaries.zip"; Sha256 = "2c1888d5d1dba377fc7fa14444cf556963747ff9a0a289a3599cf09da03b9e2e" }
        )
        foreach ($src in $wixSources) {
            try {
                Write-Host "下载 WiX 工具集：$($src.Url)"
                [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
                Invoke-WebRequest -Uri $src.Url -OutFile $zipPath -UseBasicParsing -TimeoutSec 120
                $actual = (Get-FileHash -Path $zipPath -Algorithm SHA256).Hash.ToLower()
                if ($actual -ne $src.Sha256) {
                    Write-Warning "WiX 压缩包 SHA-256 校验失败（期望 $($src.Sha256)，实际 $actual），已丢弃该文件。"
                    Remove-Item $zipPath -Force -ErrorAction SilentlyContinue
                    continue
                }
                if (Test-Path $wix) { Remove-Item $wix -Recurse -Force }
                Expand-Archive -Path $zipPath -DestinationPath $wix -Force
                if (Test-Path (Join-Path $wix "candle.exe")) { break }
            } catch { Write-Host "下载失败：$($_.Exception.Message)" }
        }
    }
    if (-not (Test-Path (Join-Path $wix "candle.exe"))) {
        Write-Warning "未找到 WiX 工具集（candle.exe / light.exe），跳过安装包生成。便携版已生成，可直接使用 GenesisEditor-Portable\GenesisEditor.exe。"
    } else {
        $env:PATH = "$wix;$env:PATH"
        $destInst = "target\jpackage-installer"
        if (Test-Path $destInst) { Remove-Item $destInst -Recurse -Force }
        Write-Host "生成安装包（WiX）..."
        $ErrorActionPreference = "Continue"
        & $jpackage @common --type exe --dest $destInst --win-dir-chooser --win-menu --win-menu-group "Genesis 起源图文编辑器" --win-shortcut --win-upgrade-uuid "7f3f2c5e-9a1b-4d2e-8f6a-3b5c9d1e2f40" --file-associations "packaging\file-associations.properties"
        $code = $LASTEXITCODE
        $ErrorActionPreference = "Stop"
        if ($code -ne 0) { throw "jpackage installer 失败" }
        $setup = Get-ChildItem $destInst -Filter "*.exe" | Select-Object -First 1
        if ($setup) {
            Copy-Item $setup.FullName "GenesisEditor-Setup-$Version.exe" -Force
            Write-Host "安装包已生成：GenesisEditor-Setup-$Version.exe"
        }
    }
}
Write-Host "打包完成。"
