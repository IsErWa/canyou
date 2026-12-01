# A5-1 版本归一规则对拍：scripts\stamp_version.ps1（PC）vs scripts\android_version.ps1（APK）。
#
# 做法：在临时目录里搭一个只有 scripts/ 与 build/windows/ 的最小仓库镜像，把 PC 的
# stamp_version.ps1 拷进去跑样本；同一批样本再喂给 android_version.ps1。
# 两者的归一结果（label）必须逐条相同，非法样本必须双双失败。
#
# 顺带守卫：仓库里的 build/windows/versioninfo.json 在整轮测试前后 sha256 不变
# （对拍跑的是副本，不能把 PC 的版本信息改脏）。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-version.ps1
# 退出码：0 = 全部一致，非 0 = 有差异（明细已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$work = Join-Path $repo "tools\probe\out\version"
if (Test-Path $work) {
    Remove-Item -Recurse -Force $work
}
New-Item -ItemType Directory -Force -Path $work | Out-Null

$pcScript = Join-Path $PSScriptRoot "stamp_version.ps1"
$androidScript = Join-Path $PSScriptRoot "android_version.ps1"
$versionInfo = Join-Path $repo "build\windows\versioninfo.json"
if (-not (Test-Path $pcScript) -or -not (Test-Path $androidScript) -or -not (Test-Path $versionInfo)) {
    Write-Host "缺少脚本或 build/windows/versioninfo.json"
    exit 2
}

$before = (Get-FileHash $versionInfo -Algorithm SHA256).Hash

# 最小镜像：$sandbox\scripts\stamp_version.ps1 + $sandbox\build\windows\versioninfo.json
$sandbox = Join-Path $work "repo"
New-Item -ItemType Directory -Force -Path (Join-Path $sandbox "scripts") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $sandbox "build\windows") | Out-Null
Copy-Item $pcScript (Join-Path $sandbox "scripts\stamp_version.ps1") -Force
Copy-Item $versionInfo (Join-Path $sandbox "build\windows\versioninfo.json") -Force

function Get-PcResult([string]$Sample) {
    $verFile = Join-Path $work "pc-ver.txt"
    if (Test-Path $verFile) { Remove-Item $verFile -Force }
    $env:VER = $Sample
    $env:VERFILE = $verFile
    $ErrorActionPreference = "Continue"
    & (Join-Path $sandbox "scripts\stamp_version.ps1") 2>&1 | Out-Null
    $code = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($code -ne 0) {
        return $null
    }
    # PC 有两条归一结果：VERFILE（带 v 前缀，用于文件名/链接器）与 versioninfo 的 ProductVersion（label）
    $info = Get-Content (Join-Path $sandbox "build\windows\versioninfo.json") -Raw -Encoding UTF8 | ConvertFrom-Json
    return @{
        release = [IO.File]::ReadAllText($verFile, [Text.Encoding]::UTF8)
        label   = [string]$info.StringFileInfo.ProductVersion
    }
}

function Get-AndroidVersion([string]$Sample) {
    $props = Join-Path $work "android.properties"
    if (Test-Path $props) { Remove-Item $props -Force }
    $ErrorActionPreference = "Continue"
    & $androidScript -Version $Sample -Out $props 2>&1 | Out-Null
    $code = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($code -ne 0) {
        return $null
    }
    $map = @{}
    foreach ($line in [IO.File]::ReadAllLines($props, [Text.Encoding]::UTF8)) {
        if ($line -match '^([^=]+)=(.*)$') {
            $map[$Matches[1]] = $Matches[2]
        }
    }
    return $map
}

# 样本：合法的不带后缀版本、带引号、尾随空白（build.bat 里 `set VER=v1.0.1 && ...` 的真实形态）、
# 预发布、dev；非法两类。注意 `" v1.0.1 "`（引号包住带空白的串）在 PC 侧也是非法的 ——
# PC 的 Trim 顺序是先 Trim() 再 Trim('"')，不会再去掉引号内侧的空白，两端保持一致。
$valid = @("v1.0.1", '"v1.0.1"', "v1.0.1 ", "v1.0.1-rc1", "dev", "2.3", "0.0.1", "v2099.999.999")
$invalid = @("abc", "1.2.3.4.5", '" v1.0.1 "')

$failures = New-Object System.Collections.Generic.List[string]
$checked = 0

foreach ($sample in $valid) {
    $checked++
    $pc = Get-PcResult $sample
    $android = Get-AndroidVersion $sample
    if ($null -eq $pc) {
        $failures.Add(("合法样本 {0}：stamp_version.ps1 失败" -f $sample))
        continue
    }
    if ($null -eq $android) {
        $failures.Add(("合法样本 {0}：android_version.ps1 失败" -f $sample))
        continue
    }
    if ($pc.label -ne $android["versionName"]) {
        $failures.Add(("合法样本 {0}：ProductVersion 不一致（PC {1} / APK {2}）" -f $sample, $pc.label, $android["versionName"]))
        continue
    }
    if ($pc.release -ne $android["releaseVersion"]) {
        $failures.Add(("合法样本 {0}：VERFILE 不一致（PC {1} / APK {2}）" -f $sample, $pc.release, $android["releaseVersion"]))
        continue
    }
    if (-not $android["versionCode"]) {
        $failures.Add(("合法样本 {0}：缺 versionCode" -f $sample))
        continue
    }
    Write-Host ("{0,-18} → label {1,-14} release {2,-14} versionCode {3}" -f $sample, $pc.label, $pc.release, $android["versionCode"])
}

foreach ($sample in $invalid) {
    $checked++
    $pc = Get-PcResult $sample
    $android = Get-AndroidVersion $sample
    if ($null -ne $pc) {
        $failures.Add(("非法样本 {0}：stamp_version.ps1 竟然接受了（{1}）" -f $sample, $pc.release))
    }
    if ($null -ne $android) {
        $failures.Add(("非法样本 {0}：android_version.ps1 竟然接受了" -f $sample))
    }
    if ($null -eq $pc -and $null -eq $android) {
        Write-Host ("{0,-18} → 两端都拒绝" -f $sample)
    }
}

# versionCode 单调：1.0.1 < 1.0.2 < 1.1.0 < 2.0.0
$order = @("v1.0.1", "v1.0.2", "v1.1.0", "v2.0.0")
$codes = @()
foreach ($sample in $order) {
    $android = Get-AndroidVersion $sample
    if ($null -eq $android) {
        $failures.Add(("单调性样本 {0} 失败" -f $sample))
        continue
    }
    $codes += [int64]$android["versionCode"]
}
for ($i = 1; $i -lt $codes.Count; $i++) {
    if ($codes[$i] -le $codes[$i - 1]) {
        $failures.Add(("versionCode 不单调：{0}" -f ($codes -join " < ")))
        break
    }
}

$after = (Get-FileHash $versionInfo -Algorithm SHA256).Hash
if ($before -ne $after) {
    $failures.Add("build/windows/versioninfo.json 被对拍改脏了（应只动沙盒副本）")
}

if ($failures.Count -ne 0) {
    Write-Host ("版本对拍失败：{0} 项" -f $failures.Count)
    $failures | ForEach-Object { Write-Host $_ }
    exit 1
}

Write-Host ("版本对拍通过：{0} 个样本与 stamp_version.ps1 一致，versionCode 单调（{1}）" -f $checked, ($codes -join " < "))
exit 0
