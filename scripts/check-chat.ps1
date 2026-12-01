# A2-13 对拍检查：Go 的聊天（chat.Manager + /ws/chat + gorilla）对比 Kotlin 的
# ChatManager + ChatRoom + HttpServer + WsConn。
#
# 步骤：go run gochat 起真监听的服务、用原始 WS 客户端跑用例清单并写报告 →
# 编译 Kotlin 探针（与 android 源码同一个编译单元，才能访问 internal 的 MessageStore 等）→
# 运行同一个清单 → 逐行 diff。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-chat.ps1
# 退出码：0 = 完全一致，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$dbHome = Join-Path $a0 "chatdb"
$cases = Join-Path $a0 "chatcases.txt"
$goOut = Join-Path $a0 "gochat.txt"
$ktOut = Join-Path $a0 "kotlin-chat.txt"

New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. Go oracle：每次重建库与清单，避免上一次的残留记录混进比对
$goLog = Join-Path $a0 "gochat.log"
Push-Location $repo
$ErrorActionPreference = "Continue"
& go run ./tools/probe/gochat -dbhome $dbHome -out $goOut -cases $cases 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $goLog -Encoding utf8
$goExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
Pop-Location
if ($goExit -ne 0) {
    Write-Host "gochat 失败，退出码 $goExit"
    Get-Content $goLog | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
    exit $goExit
}
if (-not (Test-Path $cases)) {
    Write-Host "缺少用例清单: $cases"
    exit 2
}

# 2. 与 check-kotlin.ps1 相同的 kotlinc / JDK 定位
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

# 3. 探针与 android 源码一起编译
$classes = Join-Path $outRoot "chatcheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-chatcheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "ChatCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 4. 跑 Kotlin 侧
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
$ktLog = Join-Path $a0 "kotlin-chat.log"
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.ChatCheckKt $cases $ktOut 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $ktLog -Encoding utf8
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($runExit -ne 0) {
    Write-Host "ChatCheck 运行失败，退出码 $runExit"
    Get-Content $ktLog | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
    exit $runExit
}

# 5. 逐行比对：两边都由程序直接写 UTF-8（不经过控制台编码）；位置必须对齐
$goLines = [IO.File]::ReadAllLines($goOut, [Text.Encoding]::UTF8)
$ktLines = [IO.File]::ReadAllLines($ktOut, [Text.Encoding]::UTF8)
$diff = Compare-Object $goLines $ktLines -SyncWindow 0
if ($diff) {
    Write-Host "对拍差异（<= 是 Go，=> 是 Kotlin）："
    $diff | Select-Object -First 40 | ForEach-Object { Write-Host ("{0} {1}" -f $_.SideIndicator, $_.InputObject) }
    exit 1
}

Write-Host ("对拍通过：{0} 行完全一致（{1}）" -f $goLines.Count, $goOut)
exit 0
