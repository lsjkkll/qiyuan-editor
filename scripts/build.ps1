# 起源图文编辑器 · 构建脚本（编译、运行单元测试、打包可执行 jar 与依赖库）
# 用法： powershell -ExecutionPolicy Bypass -File scripts\build.ps1 [-SkipTests]
param([switch]$SkipTests)
$ErrorActionPreference = "Stop"
function Invoke-Capture([string]$Exe, [string[]]$ArgList) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try { $out = & $Exe @ArgList 2>&1 | Out-String } finally { $ErrorActionPreference = $prev }
    return $out
}
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

function Find-Jdk21 {
    $cands = @()
    if ($env:JAVA_HOME) { $cands += $env:JAVA_HOME }
    $cands += "C:\Program Files\Microsoft\jdk-21.0.3.9-hotspot"
    foreach ($base in @("C:\Program Files\Eclipse Adoptium", "C:\Program Files\Java", "C:\Program Files\Microsoft", "C:\Program Files\Zulu", "C:\Program Files\BellSoft")) {
        if (Test-Path $base) { Get-ChildItem $base -Directory -ErrorAction SilentlyContinue | ForEach-Object { $cands += $_.FullName } }
    }
    foreach ($c in $cands) {
        if (-not $c) { continue }
        $javac = Join-Path $c "bin\javac.exe"
        if (Test-Path $javac) {
            $ver = Invoke-Capture (Join-Path $c "bin\java.exe") @("-version")
            if ($ver -match '"21[\.\s"]' -or $ver -match 'openjdk 21') { return $c }
        }
    }
    throw "未找到 JDK 21。请安装 JDK 21（如 Microsoft OpenJDK 21）并设置 JAVA_HOME 后重试。"
}

$jdk = Find-Jdk21
$env:JAVA_HOME = $jdk
Write-Host "使用 JDK：$jdk"

$mvn = Join-Path $Root ".toolchain\apache-maven-3.9.16\bin\mvn.cmd"
if (-not (Test-Path $mvn)) { $mvn = "mvn" }
Write-Host "使用 Maven：$mvn"

# 若当前目录位于 Git 仓库中，把提交号写入 jar MANIFEST（关于对话框显示）
$gitCommit = "dev"
try {
    $prevEap = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    $gOut = & git rev-parse --short HEAD 2>$null | Out-String
    $gCode = $LASTEXITCODE; $ErrorActionPreference = $prevEap
    if ($gCode -eq 0 -and $gOut.Trim()) { $gitCommit = $gOut.Trim() }
} catch { }
Write-Host "Git 提交：$gitCommit"

$mvnArgs = @("-B", "package", "-Dgit.commit=$gitCommit")
if ($SkipTests) { $mvnArgs += "-DskipTests" }
$ErrorActionPreference = "Continue"
& $mvn @mvnArgs
$code = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($code -ne 0) { throw "Maven 构建失败（退出码 $code）" }
Write-Host ""
Write-Host "构建完成：target\GenesisEditor-1.0.2.jar ；依赖库：target\lib"
