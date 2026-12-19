# 起源图文编辑器 · 开发运行脚本（使用 target/classes 与 target/lib 启动）
# 用法： powershell -ExecutionPolicy Bypass -File scripts\run.ps1 [文件路径] [--selftest 输出目录]
param([Parameter(ValueFromRemainingArguments = $true)] $Rest)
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
    foreach ($base in @("C:\Program Files\Eclipse Adoptium", "C:\Program Files\Java", "C:\Program Files\Microsoft")) {
        if (Test-Path $base) { Get-ChildItem $base -Directory -ErrorAction SilentlyContinue | ForEach-Object { $cands += $_.FullName } }
    }
    foreach ($c in $cands) {
        if (-not $c) { continue }
        if (Test-Path (Join-Path $c "bin\javac.exe")) {
            $ver = Invoke-Capture (Join-Path $c "bin\java.exe") @("-version")
            if ($ver -match '"21[\.\s"]' -or $ver -match 'openjdk 21') { return $c }
        }
    }
    throw "未找到 JDK 21"
}
$jdk = Find-Jdk21

if (-not (Test-Path "target\classes\cn\genesis\editor\Launcher.class") -or -not (Test-Path "target\lib")) {
    Write-Host "尚未构建，先执行 build.ps1 ..."
    & (Join-Path $PSScriptRoot "build.ps1") -SkipTests
}

$libs = Get-ChildItem "target\lib\*.jar" | Where-Object { -not ($_.Name -like 'javafx-*' -and $_.Name -notlike '*-win.jar') } | ForEach-Object { "target\lib\$($_.Name)" }
$cp = (@("target\classes") + $libs) -join ";"
$jargs = @("-Dfile.encoding=UTF-8", "-Dcom.sun.webkit.useHTTP2Loader=false", "-cp", $cp, "cn.genesis.editor.Launcher")
if ($Rest) { $jargs += $Rest }
$ErrorActionPreference = "Continue"
& (Join-Path $jdk "bin\java.exe") @jargs
$code = $LASTEXITCODE
$ErrorActionPreference = "Stop"
exit $code
