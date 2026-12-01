# 一条命令跑完全部可离线执行的验证（AGENTS.md「接手协议」第 4 步）。
#
# 顺序刻意从「PC 侧是否被污染」开始，再谈双端一致性，最后才是编译与探针：
#   1. check-pc.ps1        —— go build / vet / test + `git diff go-pc` 必须为空
#   2. check-contract.ps1  —— 契约漂移守卫 + 8 个契约对拍 + 4 个回归脚本
#   3. check-version.ps1   —— PC stamp_version.ps1 ↔ android_version.ps1 归一规则对拍
#   4. check-kotlin.ps1    —— android/ 全量源码 + 探针替身编译（无需 SDK）
#   5. check-android.ps1   —— 真 Gradle 构建 + APK 内资产逐字节比对（需 JDK17/SDK，缺则 SKIP）
#   6. tools\probe\run.ps1 —— Phase 0 三项探针（zip / HTTP / WS）
#
# 第 4 步与第 5 步不能互相替代：Kotlin 替身拦不住「Java 重载签名差异」类错误（K-54），
# 真构建拦不住无 SDK 的机器；两者并行存在才能既普及又可信。
# Maven 镜像：若本机直连 Maven Central 很慢，先设 CANYOU_MAVEN_MIRROR / CANYOU_GOOGLE_MIRROR（K-53）。
#
# 不在本脚本内的验证：
#   - .github/workflows/android.yml 首次触发（需推 tag）
#   - 真机手测与安卓截图（需安卓设备，docs/android/DEVICE-CHECKLIST.md）
#   - 浏览器矩阵（需手动起 18082 预览 + 19222 CDP，见 STATUS.md A4-3）
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1 [-SkipProbe] [-SkipContract] [-SkipAndroid]
# 退出码：0 = 全部通过，非 0 = 有步骤失败（失败明细在末尾汇总）。

param(
    [switch]$SkipProbe,
    [switch]$SkipContract,
    [switch]$SkipAndroid
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$steps = New-Object System.Collections.Generic.List[object]

$steps.Add(@{ Name = "check-pc"; Script = (Join-Path $PSScriptRoot "check-pc.ps1") })
if (-not $SkipContract) {
    $steps.Add(@{ Name = "check-contract"; Script = (Join-Path $PSScriptRoot "check-contract.ps1") })
}
$steps.Add(@{ Name = "check-version"; Script = (Join-Path $PSScriptRoot "check-version.ps1") })
$steps.Add(@{ Name = "check-kotlin"; Script = (Join-Path $PSScriptRoot "check-kotlin.ps1") })
if (-not $SkipAndroid) {
    $steps.Add(@{ Name = "check-android"; Script = (Join-Path $PSScriptRoot "check-android.ps1") })
}
if (-not $SkipProbe) {
    $steps.Add(@{ Name = "phase0-probe"; Script = (Join-Path $repo "tools\probe\run.ps1") })
}

$logs = Join-Path $repo "tools\probe\out\check-all"
New-Item -ItemType Directory -Force -Path $logs | Out-Null

$failed = New-Object System.Collections.Generic.List[string]
$index = 0
$started = Get-Date

foreach ($step in $steps) {
    $index++
    Write-Host ("[{0}/{1}] {2} ..." -f $index, $steps.Count, $step.Name)
    $log = Join-Path $logs ($step.Name + ".log")
    $errLog = Join-Path $logs ($step.Name + ".err.log")
    $stepStart = Get-Date
    # 每步开子进程跑：这些脚本都用 exit 表达结果，而 PS 5.1 里 `& script 2>&1 | Set-Content`
    # 遇到 exit 会把管道直接拆掉 —— 日志恰恰在「失败」这条最需要它的分支上不落盘（再把本脚本自己
    # 因读不到日志而抛异常，后面几项干脆不跑了）。Write-Host 走信息流也不会进管道。
    $proc = Start-Process -FilePath "powershell.exe" -NoNewWindow -Wait -PassThru `
        -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ('"' + $step.Script + '"')) `
        -RedirectStandardOutput $log -RedirectStandardError $errLog
    $code = $proc.ExitCode
    # 两个流分开重定向（同一个文件会被锁），把 stderr 并回主日志，失败时只看一份就够了
    if (Test-Path $errLog) {
        if ((Get-Item $errLog).Length -gt 0) {
            Get-Content $errLog -Encoding UTF8 | Add-Content -Path $log -Encoding UTF8
        }
        Remove-Item $errLog -Force
    }
    $seconds = [Math]::Round(((Get-Date) - $stepStart).TotalSeconds, 1)
    if ($code -ne 0) {
        $failed.Add(("{0}（退出码 {1}，{2} 秒，日志 {3}）" -f $step.Name, $code, $seconds, $log))
        Write-Host ("    失败，退出码 {0}；日志尾部：" -f $code)
        $previous = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        if (Test-Path $log) {
            Get-Content $log -Encoding UTF8 | Select-Object -Last 15 | ForEach-Object { Write-Host ("    " + $_) }
        }
        $ErrorActionPreference = $previous
        continue
    }
    Write-Host ("    通过（{0} 秒）" -f $seconds)
}

$total = [Math]::Round(((Get-Date) - $started).TotalSeconds, 1)
Write-Host ""
if ($failed.Count -ne 0) {
    Write-Host ("== 验证失败：{0}/{1} 步未通过，总 {2} 秒 ==" -f $failed.Count, $steps.Count, $total)
    $failed | ForEach-Object { Write-Host ("- " + $_) }
    exit 1
}

Write-Host ("== 全部离线验证通过：{0} 步，总 {1} 秒 ==" -f $steps.Count, $total)
exit 0
