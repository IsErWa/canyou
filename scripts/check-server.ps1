# A3-1 装配冒烟：用 `ShareServer` 真起 HTTP 服务（真前端资产、真 zip/upload/list），
# 再用 `java.net.http.HttpClient` 把关键路径打一遍。
#
# 步骤：编译 android 源码 + kotlin-stub + kotlin-servercheck → 运行 ServerCheck
# → 透传它的退出码与日志末尾。
#
# 与 A2-* 的分工：语义由逐行对拍锁住，这里只证明「装配」是通的
# （路由顺序、门禁包裹、记账与限速配对、静态资源与页面壳在同一条链路上）。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-server.ps1
# 退出码：0 = 全部断言通过，非 0 = 有失败项（失败明细已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. 与 check-kotlin.ps1 相同的 kotlinc / JDK 定位
$kotlinc = $null
$onPath = Get-Command "kotlinc.bat" -ErrorAction SilentlyContinue
if ($onPath) {
    $kotlinc = $onPath.Source
} else {
    foreach ($root in @("C:\Program Files\JetBrains", "$env:LOCALAPPDATA\Programs")) {
        if (-not (Test-Path $root)) {
            continue
        }
        $hit = Get-ChildItem $root -Recurse -Depth 5 -Filter "kotlinc.bat" -ErrorAction SilentlyContinue |
            Select-Object -First 1
        if ($hit) {
            $kotlinc = $hit.FullName
            break
        }
    }
}
if (-not $kotlinc) {
    Write-Host "未找到 kotlinc"
    exit 2
}
$jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if ($jdk) {
    $env:JAVA_HOME = $jdk.FullName
}

# 2. 探针与 android 源码一起编译（同一编译单元，签名不匹配会当场失败）
$classes = Join-Path $outRoot "servercheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-servercheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "ServerCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 3. 真起服务：资源根与夹具目录都落在 tools\probe\out 下
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
$work = Join-Path $a0 "servercheck"
$log = Join-Path $a0 "servercheck.log"
Push-Location $repo
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.ServerCheckKt $work 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $log -Encoding utf8
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
Pop-Location

Get-Content $log | ForEach-Object { Write-Host $_ }
if ($runExit -ne 0) {
    Write-Host "服务冒烟失败，退出码 $runExit"
    exit $runExit
}
exit 0
