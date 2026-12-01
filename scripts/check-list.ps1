# A2-6 对拍检查：Go 的 /api/list（share.NewHandler）对比 Kotlin 的 ListApi。
#
# 步骤：go run golist 造夹具并输出 oracle → 编译 Kotlin 探针（与 android 源码同一个
# 编译单元，才能访问 internal 的 HttpRequest/HttpResponse 构造器）→ 运行 → 逐行 diff。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-list.ps1
#
# 退出码：0 = 完全一致，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$fixture = Join-Path $a0 "listroot"
$manifest = Join-Path $a0 "listcases.txt"
$goOut = Join-Path $a0 "golist.txt"
$ktOut = Join-Path $a0 "kotlin-list.txt"

New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. Go oracle：每次都重建夹具，避免上一次的残留文件混进列表
Push-Location $repo
& go run ./tools/probe/golist -root $fixture | Out-File -FilePath $goOut -Encoding utf8
$goExit = $LASTEXITCODE
Pop-Location
if ($goExit -ne 0) {
    Write-Host "golist 失败，退出码 $goExit"
    exit $goExit
}
if (-not (Test-Path $manifest)) {
    Write-Host "缺少用例清单: $manifest"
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
$classes = Join-Path $outRoot "listcheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-listcheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "ListCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 4. 跑 Kotlin 侧，输出与 golist 同格式的文本。
# 编译产物是目录而不是 -include-runtime 的 jar，需要把 kotlinc 自带的 stdlib 也上 classpath。
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.ListCheckKt $manifest |
    Out-File -FilePath $ktOut -Encoding utf8
$runExit = $LASTEXITCODE
if ($runExit -ne 0) {
    Write-Host "ListCheck 运行失败，退出码 $runExit"
    Get-Content $ktOut | Select-Object -First 40 | ForEach-Object { Write-Host $_ }
    exit $runExit
}

# 5. 逐行比对：位置必须对齐（SyncWindow 0），否则顺序差异会互相抵消
$goLines = Get-Content $goOut
$ktLines = Get-Content $ktOut
$diff = Compare-Object $goLines $ktLines -SyncWindow 0
if ($diff) {
    Write-Host "对拍差异（<= 是 Go，=> 是 Kotlin）："
    $diff | Select-Object -First 40 | ForEach-Object { Write-Host ("{0} {1}" -f $_.SideIndicator, $_.InputObject) }
    exit 1
}

Write-Host ("对拍通过：{0} 行完全一致（{1}）" -f $goLines.Count, $goOut)
exit 0
