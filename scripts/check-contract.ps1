# A4-1 + A4-2 契约回归：先查「PC 行为是否偷偷变了」，再查「安卓是否还对得上」。
#
# 两段：
#   1. 漂移守卫：按 scripts\record-contract.ps1 重录到临时目录，与入库的 contract/ 逐文件比字节。
#      PC 侧改了行为却没重录 → 这里失败（PLAN §8：PC 改动必须在同一提交里更新 fixtures）。
#   2. 双端对拍：跑全部 check-*.ps1（Go 现算 vs Kotlin），再把 Kotlin 的产物与 contract/ 的
#      oracle 逐行比一次 —— 前者证明两端同源，后者证明「Kotlin 认的就是契约那份」。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-contract.ps1 [-FixturesOnly] [-ParityOnly]
# 退出码：0 = 全部通过，非 0 = 有失败（明细已打印）。
#
# 说明：netinfo / sql / server / app 没有可录的跨语言夹具（见 record-contract.ps1 头注），
# 它们只做第 2 段的 pass/fail 回归，不做漂移比对。

param(
    [switch]$FixturesOnly,
    [switch]$ParityOnly
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$contract = Join-Path $repo "contract"
$fresh = Join-Path $repo "tools\probe\out\contract-fresh"
$a0 = Join-Path $repo "tools\probe\out\a0"

if (-not (Test-Path $contract)) {
    Write-Host "缺少 contract/ 目录：先跑 scripts\record-contract.ps1"
    exit 2
}

$failures = New-Object System.Collections.Generic.List[string]

# ---------- 第 1 段：漂移守卫 ----------
if (-not $ParityOnly) {
    Write-Host "== 第 1 段：契约漂移检查 =="
    if (Test-Path $fresh) {
        Remove-Item -Recurse -Force $fresh
    }
    $recorder = Join-Path $PSScriptRoot "record-contract.ps1"
    $log = Join-Path $repo "tools\probe\out\contract-fresh.log"
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $log) | Out-Null
    $ErrorActionPreference = "Continue"
    & $recorder -Out $fresh 2>&1 | Set-Content -Path $log -Encoding utf8
    $recordExit = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($recordExit -ne 0) {
        Write-Host ("重录失败，退出码 {0}（日志 {1}）" -f $recordExit, $log)
        Get-Content $log | Select-Object -Last 20 | ForEach-Object { Write-Host $_ }
        exit $recordExit
    }

    $left = Get-ChildItem $contract -Recurse -File |
        Where-Object { $_.Name -ne "manifest.json" -and $_.Name -ne "README.md" } |
        Sort-Object FullName
    $right = Get-ChildItem $fresh -Recurse -File |
        Where-Object { $_.Name -ne "manifest.json" -and $_.Name -ne "README.md" } |
        Sort-Object FullName
    $rightByRel = @{}
    foreach ($f in $right) {
        $rightByRel[$f.FullName.Substring($fresh.Length + 1)] = $true
    }

    $checked = 0
    foreach ($f in $left) {
        $rel = $f.FullName.Substring($contract.Length + 1)
        $other = Join-Path $fresh $rel
        if (-not (Test-Path $other)) {
            $failures.Add("漂移：契约里有 $rel，重录产物里没有")
            continue
        }
        $checked++
        $a = [IO.File]::ReadAllBytes($f.FullName)
        $b = [IO.File]::ReadAllBytes($other)
        if ($a.Length -ne $b.Length -or [Convert]::ToBase64String($a) -ne [Convert]::ToBase64String($b)) {
            $offset = -1
            $limit = [Math]::Min($a.Length, $b.Length)
            for ($i = 0; $i -lt $limit; $i++) {
                if ($a[$i] -ne $b[$i]) { $offset = $i; break }
            }
            $failures.Add(("漂移：{0}（契约 {1} 字节 / 重录 {2} 字节，首个差异偏移 {3}）" -f `
                        $rel, $a.Length, $b.Length, $offset))
        }
        $rightByRel.Remove($rel) | Out-Null
    }
    foreach ($extra in $rightByRel.Keys) {
        $failures.Add("漂移：重录多出 $extra（契约里没有）")
    }

    # 参考 zip 不入库，用总清单里的摘要核对
    $manifestPath = Join-Path $contract "manifest.json"
    if (Test-Path $manifestPath) {
        $manifest = Get-Content $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
        $zipPath = Join-Path $repo "tools\probe\out\contractwork\ref.zip"
        if (Test-Path $zipPath) {
            $bytes = (Get-Item $zipPath).Length
            $sha = (Get-FileHash $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($bytes -ne $manifest.reference_zip.bytes -or $sha -ne $manifest.reference_zip.sha256) {
                $failures.Add(("漂移：参考 zip 摘要不符（契约 {0} 字节 / {1}，重录 {2} 字节 / {3}）" -f `
                            $manifest.reference_zip.bytes, $manifest.reference_zip.sha256, $bytes, $sha))
            }
        } else {
            $failures.Add("漂移：重录没有产出参考 zip")
        }
    } else {
        $failures.Add("缺少 contract/manifest.json")
    }

    if ($failures.Count -eq 0) {
        Write-Host ("漂移检查通过：{0} 个文件逐字节一致，参考 zip 摘要一致" -f $checked)
    } else {
        Write-Host ("漂移检查失败：{0} 项" -f $failures.Count)
        $failures | Select-Object -First 20 | ForEach-Object { Write-Host $_ }
    }
    $driftCount = $failures.Count
}

# ---------- 第 2 段：双端对拍 ----------
if (-not $FixturesOnly) {
    Write-Host "== 第 2 段：双端对拍 =="
    $pair = @(
        @{ Script = "check-list.ps1"; Kotlin = "kotlin-list.txt"; Oracle = "list\oracle.txt" },
        @{ Script = "check-zipdl.ps1"; Kotlin = "kotlin-zipdl.txt"; Oracle = "zipdl\oracle.txt" },
        @{ Script = "check-upload.ps1"; Kotlin = "kotlin-upload.txt"; Oracle = "upload\oracle.txt" },
        @{ Script = "check-downloads.ps1"; Kotlin = "kotlin-downloads.txt"; Oracle = "downloads\oracle.txt" },
        @{ Script = "check-gate.ps1"; Kotlin = "kotlin-gate.txt"; Oracle = "gate\oracle.txt" },
        @{ Script = "check-chat.ps1"; Kotlin = "kotlin-chat.txt"; Oracle = "chat\oracle.txt" },
        @{ Script = "check-config.ps1"; Kotlin = "kotlin-config.txt"; Oracle = "config\oracle.txt" },
        @{ Script = "check-webui.ps1"; Kotlin = "kotlin-webui.txt"; Oracle = "webui\oracle.txt" }
    )
    $regression = @("check-zip.ps1", "check-sql.ps1", "check-server.ps1", "check-app.ps1")

    $runLogs = Join-Path $repo "tools\probe\out\contract-logs"
    New-Item -ItemType Directory -Force -Path $runLogs | Out-Null

    foreach ($case in $pair) {
        $script = Join-Path $PSScriptRoot $case.Script
        $log = Join-Path $runLogs ($case.Script + ".log")
        $ErrorActionPreference = "Continue"
        & $script 2>&1 | Set-Content -Path $log -Encoding utf8
        $code = $LASTEXITCODE
        $ErrorActionPreference = "Stop"
        if ($code -ne 0) {
            $failures.Add(("{0} 失败，退出码 {1}（日志 {2}）" -f $case.Script, $code, $log))
            continue
        }
        # 直接证据：Kotlin 的产物与契约里的 oracle 逐行一致
        $kt = Join-Path $a0 $case.Kotlin
        $oracle = Join-Path $contract $case.Oracle
        if (-not (Test-Path $kt)) {
            $failures.Add(("{0} 没产出 {1}" -f $case.Script, $case.Kotlin))
            continue
        }
        if (-not (Test-Path $oracle)) {
            $failures.Add(("契约缺少 {0}" -f $case.Oracle))
            continue
        }
        $ktLines = [IO.File]::ReadAllLines($kt, [Text.Encoding]::UTF8)
        $oracleLines = [IO.File]::ReadAllLines($oracle, [Text.Encoding]::UTF8)
        $diff = Compare-Object $oracleLines $ktLines -SyncWindow 0
        if ($diff) {
            $failures.Add(("{0}：Kotlin 与契约 oracle 有 {1} 行差异（<= 契约，=> Kotlin）" -f $case.Oracle, $diff.Count))
            $diff | Select-Object -First 6 | ForEach-Object { Write-Host ("{0} {1}" -f $_.SideIndicator, $_.InputObject) }
            continue
        }
        Write-Host ("{0}：Kotlin 与契约一致（{1} 行）" -f $case.Oracle, $oracleLines.Count)
    }

    foreach ($name in $regression) {
        $script = Join-Path $PSScriptRoot $name
        $log = Join-Path $runLogs ($name + ".log")
        $ErrorActionPreference = "Continue"
        & $script 2>&1 | Set-Content -Path $log -Encoding utf8
        $code = $LASTEXITCODE
        $ErrorActionPreference = "Stop"
        if ($code -ne 0) {
            $failures.Add(("{0} 失败，退出码 {1}（日志 {2}）" -f $name, $code, $log))
            continue
        }
        Write-Host ("{0}：通过" -f $name)
    }
}

if ($failures.Count -ne 0) {
    Write-Host ("== 契约回归失败：{0} 项 ==" -f $failures.Count)
    $failures | ForEach-Object { Write-Host $_ }
    exit 1
}

Write-Host "== 契约回归通过 =="
exit 0
