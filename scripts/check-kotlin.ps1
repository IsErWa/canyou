# android/ Kotlin 源码的离线编译检查（没有 Gradle / AGP 的环境下可用的最低验证）。
#
# IntelliJ IDEA 安装目录里带了一份完整的 kotlinc 发行版，本脚本定位它并编译
# android/app/src/main/java 下的全部 Kotlin 源码，外加 BuildConfig 替身。
# 通过只能说明「语法与类型没问题」，APK 构建、资源合并、Android API 可用性仍要 Gradle。
#
# 用法（Windows PowerShell 5.1）：
#   powershell -ExecutionPolicy Bypass -File scripts\check-kotlin.ps1
#
# 退出码：0 = 编译通过，非 0 = 有编译错误（错误原文已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub")
)
$outDir = Join-Path $repo "tools\probe\out\ktcheck"

# 1. 找 kotlinc：优先系统 PATH，其次 JetBrains 各 IDE 自带的发行版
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
    Write-Host "未找到 kotlinc：请安装 IntelliJ IDEA（自带 kotlinc）或把 kotlinc.bat 放进 PATH"
    exit 2
}

# 2. kotlinc.bat 走 JAVA_HOME；用户环境的 corretto-11 偏旧，优先用 .jdks 下的 17
$jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if ($jdk) {
    $env:JAVA_HOME = $jdk.FullName
}

Write-Host "kotlinc: $kotlinc"
Write-Host "JAVA_HOME: $env:JAVA_HOME"
Write-Host "输出目录: $outDir"

# 3. 与 android/app/build.gradle.kts 的 Kotlin 1.9.24 / JVM 17 对齐。
# kotlinc 把告警写到 stderr，`$ErrorActionPreference = Stop` 会把它们当致命错误，
# 所以调用前临时放宽，只看真实退出码。
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $outDir -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$code = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($code -ne 0) {
    Write-Host "Kotlin 编译检查失败，退出码 $code"
    exit $code
}
Write-Host "Kotlin 编译检查通过"
exit 0
