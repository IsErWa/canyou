# A2-16 对拍检查：Go 的 `webui.RenderFiles` / `webui.RenderGate` 对比 Kotlin 的 `IndexRenderer`。
#
# 步骤：go run gowebui 用真模板渲染 26 个用例 → 编译 Kotlin 探针（与 android 源码同一编译单元）
# → 跑同一份清单 → 先逐行比报告（长度 + sha256），再逐文件比 HTML 字节。
#
# 报告相等说明长度与摘要一致，字节比对才是“同一份 HTML”的直接证据（转义表差一个字符就会现形）。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-webui.ps1
# 退出码：0 = 完全一致，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$web = Join-Path $a0 "webui"
$cases = Join-Path $a0 "webuicases.txt"
$goOut = Join-Path $a0 "gowebui.txt"
$ktOut = Join-Path $a0 "kotlin-webui.txt"
$goHtml = Join-Path $web "go"
$ktHtml = Join-Path $web "kt"

New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. Go oracle：真模板渲染，HTML 产物写 $goHtml
$goLog = Join-Path $a0 "gowebui.log"
Push-Location $repo
$ErrorActionPreference = "Continue"
& go run ./tools/probe/gowebui -dir $goHtml -out $goOut -cases $cases 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $goLog -Encoding utf8
$goExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
Pop-Location
if ($goExit -ne 0) {
    Write-Host "gowebui 失败，退出码 $goExit"
    Get-Content $goLog | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
    exit $goExit
}
if (-not (Test-Path $cases)) {
    Write-Host "缺少步骤清单: $cases"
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
$classes = Join-Path $outRoot "webuicheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-webuicheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "WebUiCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 4. 跑 Kotlin 侧：资源根指向 PC 版源码目录，与 go:embed 的是同一份文件
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
$ktLog = Join-Path $a0 "kotlin-webui.log"
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.WebUiCheckKt $cases $ktOut $ktHtml "internal/webui" 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $ktLog -Encoding utf8
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($runExit -ne 0) {
    Write-Host "WebUiCheck 运行失败，退出码 $runExit"
    Get-Content $ktLog | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
    exit $runExit
}

# 5. 逐行比对报告：位置必须对齐
$goLines = [IO.File]::ReadAllLines($goOut, [Text.Encoding]::UTF8)
$ktLines = [IO.File]::ReadAllLines($ktOut, [Text.Encoding]::UTF8)
$diff = Compare-Object $goLines $ktLines -SyncWindow 0
if ($diff) {
    Write-Host "对拍差异（<= 是 Go，=> 是 Kotlin）："
    $diff | Select-Object -First 40 | ForEach-Object { Write-Host ("{0} {1}" -f $_.SideIndicator, $_.InputObject) }
    exit 1
}

# 6. 逐文件比对 HTML 字节：摘要相同并不等于内容相同（碰撞、或两侧都截断）
$goFiles = Get-ChildItem $goHtml -Filter "*.html" | Sort-Object Name
$ktFiles = Get-ChildItem $ktHtml -Filter "*.html" | Sort-Object Name
if ($goFiles.Count -ne $ktFiles.Count) {
    Write-Host ("产物数量不一致：Go {0} 个，Kotlin {1} 个" -f $goFiles.Count, $ktFiles.Count)
    exit 1
}
$mismatch = 0
foreach ($left in $goFiles) {
    $right = Join-Path $ktHtml $left.Name
    if (-not (Test-Path $right)) {
        Write-Host ("缺少 Kotlin 产物: {0}" -f $left.Name)
        $mismatch++
        continue
    }
    $a = [IO.File]::ReadAllBytes($left.FullName)
    $b = [IO.File]::ReadAllBytes($right)
    if ($a.Length -ne $b.Length -or [Convert]::ToBase64String($a) -ne [Convert]::ToBase64String($b)) {
        $mismatch++
        $offset = -1
        $limit = [Math]::Min($a.Length, $b.Length)
        for ($i = 0; $i -lt $limit; $i++) {
            if ($a[$i] -ne $b[$i]) {
                $offset = $i
                break
            }
        }
        Write-Host ("HTML 字节不一致: {0}（Go {1} 字节 / Kotlin {2} 字节，首个差异偏移 {3}）" -f `
                $left.Name, $a.Length, $b.Length, $offset)
    }
}
if ($mismatch -ne 0) {
    Write-Host ("有 {0} 个 HTML 产物不一致" -f $mismatch)
    exit 1
}

Write-Host ("对拍通过：{0} 行完全一致、{1} 个 HTML 逐字节相同（{2}）" -f $goLines.Count, $goFiles.Count, $goOut)
exit 0
