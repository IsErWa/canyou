# A2-10 对拍检查：SQLite 建库/迁移（SqliteSchema + SqliteDownloadDb）。
#
# 两条腿：
#   1. Kotlin 探针（tools/probe/kotlin-sqlcheck）用「录制会话」在内存模型上跑
#      initialize 与下载记录读写，把每条语句与查询结果写进 sqlsteps.txt；
#   2. Python（tools/probe/pysql/sqlcheck.py）把同一批语句打到真 SQLite 上重放，
#      并按同一格式输出终态快照。
# 两份快照必须逐行一致：内存模型证明分支逻辑，真库证明 SQL 与迁移结果。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-sql.ps1
#
# 退出码：0 = 完全一致，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$steps = Join-Path $a0 "sqlsteps.txt"
$ktOut = Join-Path $a0 "kotlin-sql.txt"
$pyOut = Join-Path $a0 "python-sql.txt"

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

# 2. 探针与 android 源码一起编译（SqliteSchema / SqliteDownloadDb 是 internal 可见性之外的
#    普通类，但沿用同一编译单元才能保证与 app 模块的编译结果同源）
$classes = Join-Path $outRoot "sqlcheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-sqlcheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "SqlCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 3. Kotlin 侧：录语句 + 出内存模型快照
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.SqlCheckKt $steps $ktOut 2>&1 |
    ForEach-Object { Write-Host $_ }
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($runExit -ne 0) {
    Write-Host "SqlCheck 运行失败，退出码 $runExit"
    exit $runExit
}

# 4. Python 侧：同一批语句打到真 SQLite 上重放
$python = (Get-Command "python" -ErrorAction SilentlyContinue).Source
if (-not $python) {
    Write-Host "未找到 python：真库复放需要 Python 3（自带 sqlite3）"
    exit 2
}
$script = Join-Path $repo "tools\probe\pysql\sqlcheck.py"
$ErrorActionPreference = "Continue"
& $python $script $steps $pyOut 2>&1 | ForEach-Object { Write-Host $_ }
$pyExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($pyExit -ne 0) {
    Write-Host "python 复放失败，退出码 $pyExit"
    exit $pyExit
}

# 5. 逐行比对：两边都由程序直接写 UTF-8 文件；位置必须对齐（SyncWindow 0）
$ktLines = [IO.File]::ReadAllLines($ktOut, [Text.Encoding]::UTF8)
$pyLines = [IO.File]::ReadAllLines($pyOut, [Text.Encoding]::UTF8)
$diff = Compare-Object $ktLines $pyLines -SyncWindow 0
if ($diff) {
    Write-Host "对拍差异（<= 是 Kotlin 内存模型，=> 是真 SQLite）："
    $diff | Select-Object -First 40 | ForEach-Object { Write-Host ("{0} {1}" -f $_.SideIndicator, $_.InputObject) }
    exit 1
}

Write-Host ("对拍通过：{0} 行完全一致（{1}）" -f $ktLines.Count, $ktOut)
exit 0
