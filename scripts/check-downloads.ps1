# A2-9 对拍检查：Go 的下载记账（share.DownloadRecorder + bbolt storage/downloads.go）
# 与 POST /api/downloads 对比 Kotlin 的 DownloadStore + DownloadRecorder + DownloadsApi。
#
# 步骤：go run godownloads 造用例清单 + oracle（接口响应用真实 HTTP 服务端，头部与线上一致）→
# 编译 Kotlin 探针（与 android 源码同一个编译单元，才能访问 internal 的
# HttpRequest/HttpResponse 构造器）→ 运行 → 逐行 diff。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-downloads.ps1
#
# 退出码：0 = 完全一致，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$dbHome = Join-Path $a0 "dldb"
$cases = Join-Path $a0 "downloadcases.txt"
$goOut = Join-Path $a0 "godownloads.txt"
$ktOut = Join-Path $a0 "kotlin-downloads.txt"

New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. Go oracle：每次重建记账库与用例清单，避免上一次的残留记录混进比对
# 用例里刻意有一批非法入参（非法 kind 等），真实的 DownloadRecorder 会把失败诊断写到
# stderr；Stop 会把它当致命错误。诊断改落日志文件，判定只看退出码与对拍结果。
$goLog = Join-Path $a0 "godownloads.log"
Push-Location $repo
$ErrorActionPreference = "Continue"
& go run ./tools/probe/godownloads -dbhome $dbHome -out $goOut -cases $cases 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $goLog -Encoding utf8
$goExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
Pop-Location
if ($goExit -ne 0) {
    Write-Host "godownloads 失败，退出码 $goExit"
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

# 3. 探针与 android 源码一起编译：HttpRequest/HttpResponse 的构造器是 internal
$classes = Join-Path $outRoot "downloadscheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-downloadscheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "DownloadsCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 4. 跑 Kotlin 侧，输出与 godownloads 同格式的文本
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
# Kotlin 侧同样会打印记账失败诊断到 stderr（与 Go 行为对齐），一并落日志
$ktLog = Join-Path $a0 "kotlin-downloads.log"
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.DownloadsCheckKt $cases $ktOut 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $ktLog -Encoding utf8
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($runExit -ne 0) {
    Write-Host "DownloadsCheck 运行失败，退出码 $runExit"
    exit $runExit
}

# 5. 逐行比对：两边都由程序直接写 UTF-8 文件（不经过控制台编码，否则 CJK 名称会被 GBK 往返）；
# 位置必须对齐（SyncWindow 0），否则顺序差异会互相抵消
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
