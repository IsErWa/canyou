# A5-1 安卓版本注入：把 PC 的 VER 归一规则原样搬到 APK 的 versionName / versionCode。
#
# 归一规则与 scripts\stamp_version.ps1 **完全一致**（同一段正则、同一套 Trim/去引号/'dev' 回退）：
#   v1.0.1          → label 1.0.1
#   " v1.0.1 "      → label 1.0.1（Trim + Trim('"')）
#   v1.0.1-rc1      → label 1.0.1-rc1（带预发布后缀时保留原样，只去前导 v）
#   dev（或空串归一后）→ label dev
# 由 scripts\check-version.ps1 对多个样本与 stamp_version.ps1 逐条对拍。
#
# 产物：android\version.properties（Gradle 读取；不入库，见 android\.gitignore）
#   versionName=1.0.1        ← PC 的 StringFileInfo.ProductVersion（label）
#   versionCode=1000001
#   releaseVersion=v1.0.1    ← PC 写进 %VERFILE% 的那个串，APK 文件名用 Canyou-android-<releaseVersion>.apk
#
# versionCode 方案：major*1000000 + minor*1000 + patch
#   - 单调递增，覆盖 0.0.1 … 2099.999.999 的整个区间；
#   - minor / patch 超过 999 会溢出到上一段，直接报错而不是悄悄错位；
#   - 预发布版本与同号正式版共享 versionCode（同一基线只能有一个正式版，靠 versionName 区分）。
#
# 用法：
#   $env:VER = "v1.0.1-android"; powershell -ExecutionPolicy Bypass -File scripts\android_version.ps1
#   或 powershell -ExecutionPolicy Bypass -File scripts\android_version.ps1 -Version v1.0.1
# 退出码：0 = 写盘成功，非 0 = 版本串非法（错误信息在 stderr）。

param(
    [string]$Version,
    [string]$Out
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrEmpty($Out)) {
    $Out = Join-Path $repo "android\version.properties"
}

$raw = $Version
if ([string]::IsNullOrEmpty($raw)) {
    $raw = [string]$env:VER
}

try {
    $v = $raw.Trim().Trim('"')
    if (-not $v) {
        throw 'VER 去空白与引号后为空；期望 vX.Y.Z 或 dev'
    }

    $parts = @(0, 0, 0, 0)
    $label = 'dev'
    if ($v -ne 'dev') {
        $m = [regex]::Match($v, '^[vV]?([0-9]+)(?:\.([0-9]+))?(?:\.([0-9]+))?(?:\.([0-9]+))?((?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?(?:\+[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?)$')
        if (-not $m.Success) {
            throw '版本串非法：期望 vX.Y.Z、带预发布后缀的版本，或 dev'
        }
        for ($i = 0; $i -lt 4; $i++) {
            if ($m.Groups[$i + 1].Success) {
                $parts[$i] = [uint16]::Parse($m.Groups[$i + 1].Value)
            }
        }
        $label = $parts -join '.'
        if ($m.Groups[5].Value) {
            $label = $v -replace '^[vV]', ''
        }
    }

    if ($parts[1] -gt 999 -or $parts[2] -gt 999) {
        throw ("minor({0}) 或 patch({1}) 超过 999，versionCode 会撞车" -f $parts[1], $parts[2])
    }
    $code = [int64]$parts[0] * 1000000 + [int64]$parts[1] * 1000 + [int64]$parts[2]
    if ($code -gt 2100000000) {
        throw ("versionCode {0} 超过 Android 上限 2100000000" -f $code)
    }
    if ($code -lt 1) {
        $code = 1
    }

    $dir = Split-Path -Parent $Out
    if (-not (Test-Path $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $text = "versionName=$label`nversionCode=$code`nreleaseVersion=$v`n"
    [IO.File]::WriteAllText($Out, $text, (New-Object Text.UTF8Encoding($false)))

    Write-Host ("versionName={0} versionCode={1} releaseVersion={2}（来自 {3}）" -f $label, $code, $v, $raw)
    exit 0
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
}
