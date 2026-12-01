# A2-5 回归检查：用真正的 ZipStreamWriter 重放 A0-1 夹具，与 Go 产物逐字节比对。
#
# 步骤：确认夹具（缺了就用 go run 重建）→ 编译 android/ 源码 → 编译并运行 ZipCheck。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-zip.ps1
#
# 退出码：0 = 全部通过，非 0 = 有差异（差异原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
$manifest = Join-Path $a0 "ref-store.tsv"
$refZip = Join-Path $a0 "ref-store.zip"
$kotlinZip = Join-Path $a0 "kotlin-store.zip"

if (-not (Test-Path $manifest) -or -not (Test-Path $refZip)) {
    Write-Host "夹具缺失，先用 go run ./tools/probe/gozip 重建"
    Push-Location $repo
    & go run ./tools/probe/gozip -root $a0 -zip $refZip -manifest $manifest
    $goExit = $LASTEXITCODE
    Pop-Location
    if ($goExit -ne 0) {
        Write-Host "gozip 失败，退出码 $goExit"
        exit $goExit
    }
}

# 1. 先过一遍 Kotlin 编译检查：android/ 源码有错时 zip 探针也已无意义
& (Join-Path $PSScriptRoot "check-kotlin.ps1")
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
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

$classes = Join-Path $outRoot "ktcheck"
$jar = Join-Path $outRoot "zipcheck.jar"
& $kotlinc (Join-Path $repo "tools\probe\kotlin-zipcheck\ZipCheck.kt") -cp $classes `
    -include-runtime -d $jar 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) {
    Write-Host "ZipCheck 编译失败，退出码 $LASTEXITCODE"
    exit $LASTEXITCODE
}

# 探针 jar 只带 stdlib（-include-runtime），android 的类仍在 ktcheck 里，运行时两个都要上 classpath
& "$env:JAVA_HOME\bin\java.exe" -cp "$jar;$classes" probe.ZipCheckKt $manifest $refZip $kotlinZip
exit $LASTEXITCODE
