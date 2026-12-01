# A4-5 PC 侧回归守卫：安卓分支只新增 `android/`、`contract/`、`tools/probe/`、`scripts/`、`docs/`，
# PC 的业务代码路径必须与 `go-pc` 完全一致，且原有测试全绿。
#
# 四项检查：
#   1. `go build ./...`
#   2. `go vet ./...`
#   3. `go test ./... -count=1`（含 `tests/integration`；浏览器相关用例自带环境变量开关，默认跳过）
#   4. `git diff go-pc -- internal cmd tests go.mod go.sum` 必须为空
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-pc.ps1
# 退出码：0 = 全绿，非 0 = 有失败（明细已打印）。
#
# 说明：第 4 项是「不改 PC 业务代码路径」这条约束的机器可读形式。确有必要改 PC 代码时，
# 先把 `go-pc` 上的改动合过来并单独提交，再让本脚本通过 —— 而不是放宽这里。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$failures = New-Object System.Collections.Generic.List[string]

# 浏览器验收开关只用于手工验收（STATUS.md A4-3）。它们留在环境里会让 go test 真的去起
# 18082 预览服务并等到 20 分钟，撞上 go test 默认的 10 分钟超时 —— 门禁必须显式关掉。
foreach ($previewSwitch in @("CANYOU_GATE_PREVIEW", "CANYOU_BANDWIDTH_PREVIEW", "CANYOU_UI_BROWSER")) {
    Remove-Item -Path ("Env:" + $previewSwitch) -ErrorAction SilentlyContinue
}

function Invoke-Step {
    param([string]$Label, [scriptblock]$Body)
    Write-Host ("== {0} ==" -f $Label)
    $global:LASTEXITCODE = 0
    $ErrorActionPreference = "Continue"
    & $Body
    $code = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($code -ne 0) {
        $failures.Add(("{0} 失败，退出码 {1}" -f $Label, $code))
    }
}

Push-Location $repo
try {
    Invoke-Step "go build ./..." { & go build ./... }
    Invoke-Step "go vet ./..." { & go vet ./... }
    Invoke-Step "go test ./... -count=1" { & go test ./... -count=1 }

    Write-Host "== 与 go-pc 的业务代码差异 =="
    $diff = & git diff --stat go-pc -- internal cmd tests go.mod go.sum
    if ($LASTEXITCODE -ne 0) {
        $failures.Add("git diff 失败，退出码 $LASTEXITCODE")
    } elseif ($diff) {
        $failures.Add("PC 业务代码与 go-pc 有差异（应只在 android/ 等新增目录里改动）：")
        $diff | ForEach-Object { $failures.Add("  " + $_) }
    } else {
        Write-Host "internal/、cmd/、tests/、go.mod、go.sum 与 go-pc 完全一致"
    }
} finally {
    Pop-Location
}

if ($failures.Count -ne 0) {
    Write-Host ("== PC 回归失败：{0} 项 ==" -f $failures.Count)
    $failures | ForEach-Object { Write-Host $_ }
    exit 1
}

Write-Host "== PC 回归通过 =="
exit 0
