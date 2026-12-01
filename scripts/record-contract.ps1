# A4-1 录制 contract/ 夹具：把 Go 侧（事实标准）的用例清单与 oracle 落到仓库里。
#
# 契约的含义（PLAN §8）：
#   - `contract/<case>/cases.txt` 是对拍的**输入**，`oracle.txt` 是 Go 的**期望输出**；
#   - PC 侧行为一改，这里必须同一个提交里重录，否则 `scripts\check-contract.ps1` 报漂移；
#   - 安卓侧（Kotlin 探针）以这两份文件为准，而不是每次现跑一遍 Go。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\record-contract.ps1 [-Out <目录>]
# 退出码：0 = 录制成功，非 0 = 有探针跑失败。
#
# 不进契约的用例及原因：
#   - `netinfo`：oracle 含本机真实网卡名与地址，换台机器必然不同（K-46），只留在 check-netinfo 对拍里；
#   - `sql`：没有 Go 侧 oracle，对拍的对象是真 SQLite（`tools/probe/pysql`），由 check-sql 负责；
#   - `server` / `app`：生命周期与外壳探针，没有可录的跨语言输入输出对。

param(
    [string]$Out
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrEmpty($Out)) {
    $Out = Join-Path $repo "contract"
}
$Out = [IO.Path]::GetFullPath($Out)
$work = Join-Path $repo "tools\probe\out\contractwork"

# 每次重录都从干净目录开始：残留的库或上一次的产物会把 oracle 带偏
if (Test-Path $work) {
    Remove-Item -Recurse -Force $work
}
New-Item -ItemType Directory -Force -Path $work | Out-Null

$cases = @("list", "zipdl", "upload", "downloads", "gate", "chat", "config", "webui", "zip")
foreach ($name in $cases) {
    $dir = Join-Path $Out $name
    if (Test-Path $dir) {
        Remove-Item -Recurse -Force $dir
    }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

function Invoke-Probe {
    param(
        [string]$Program,
        [string[]]$Arguments
    )
    Push-Location $repo
    $ErrorActionPreference = "Continue"
    & go run $Program @Arguments 2>&1 | ForEach-Object { Write-Host $_ }
    $code = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    Pop-Location
    if ($code -ne 0) {
        throw ("{0} 失败，退出码 {1}" -f $Program, $code)
    }
}

function Write-Utf8([string]$Path, [string]$Text) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($Path, $Text, $enc)
}

Write-Host "== 契约录制开始 =="
Write-Host ("输出目录: {0}" -f $Out)

# 1. list：oracle 走 stdout，用例清单由探针写到 root 的上一级
$listRoot = Join-Path $work "listroot"
Push-Location $repo
$listLines = & go run ./tools/probe/golist -root $listRoot 2>&1
$listExit = $LASTEXITCODE
Pop-Location
if ($listExit -ne 0) {
    throw ("golist 失败，退出码 {0}" -f $listExit)
}
Write-Utf8 (Join-Path $Out "list\oracle.txt") (($listLines -join "`n") + "`n")
Copy-Item (Join-Path $work "listcases.txt") (Join-Path $Out "list\cases.txt") -Force
Write-Host "list 完成"

# 2. zipdl：用例清单落在 root 的上一级（zipcases.txt）
Invoke-Probe "./tools/probe/gozipdl" @(
    "-root", (Join-Path $work "ziproot"),
    "-dbhome", (Join-Path $work "zipdb"),
    "-out", (Join-Path $Out "zipdl\oracle.txt")
)
Copy-Item (Join-Path $work "zipcases.txt") (Join-Path $Out "zipdl\cases.txt") -Force
Write-Host "zipdl 完成"

# 3. upload：清单与 oracle 都由探针直接写
Invoke-Probe "./tools/probe/goupload" @(
    "-root", (Join-Path $work "uploadroot"),
    "-manifest", (Join-Path $Out "upload\cases.txt"),
    "-out", (Join-Path $Out "upload\oracle.txt")
)
Write-Host "upload 完成"

# 4. 以下五个探针都收 -out / -cases
Invoke-Probe "./tools/probe/godownloads" @(
    "-dbhome", (Join-Path $work "dldb"),
    "-out", (Join-Path $Out "downloads\oracle.txt"),
    "-cases", (Join-Path $Out "downloads\cases.txt")
)
Write-Host "downloads 完成"

Invoke-Probe "./tools/probe/gogate" @(
    "-dbhome", (Join-Path $work "gatedb"),
    "-out", (Join-Path $Out "gate\oracle.txt"),
    "-cases", (Join-Path $Out "gate\cases.txt")
)
Write-Host "gate 完成"

Invoke-Probe "./tools/probe/gochat" @(
    "-dbhome", (Join-Path $work "chatdb"),
    "-out", (Join-Path $Out "chat\oracle.txt"),
    "-cases", (Join-Path $Out "chat\cases.txt")
)
Write-Host "chat 完成"

Invoke-Probe "./tools/probe/goconfig" @(
    "-dbhome", (Join-Path $work "confighome"),
    "-out", (Join-Path $Out "config\oracle.txt"),
    "-cases", (Join-Path $Out "config\cases.txt")
)
Write-Host "config 完成"

# 5. webui：oracle 是「文件名 + 长度 + sha256」报告，HTML 产物一并入库
Invoke-Probe "./tools/probe/gowebui" @(
    "-dir", (Join-Path $Out "webui\html"),
    "-out", (Join-Path $Out "webui\oracle.txt"),
    "-cases", (Join-Path $Out "webui\cases.txt")
)
Write-Host "webui 完成"

# 6. zip：参考产物 1.2 MB，只把条目清单入库，产物本身用 sha256 记录在总清单里
$refZip = Join-Path $work "ref.zip"
Invoke-Probe "./tools/probe/gozip" @(
    "-root", (Join-Path $work "zipfixture"),
    "-zip", $refZip,
    "-manifest", (Join-Path $Out "zip\manifest.txt")
)
Write-Host "zip 完成"

# 7. 总清单：每个文件的字节数与 sha256，外加参考 zip 的摘要与本次录制环境
$files = New-Object System.Collections.Generic.List[object]
Get-ChildItem $Out -Recurse -File |
    Where-Object { $_.Name -ne "manifest.json" -and $_.Name -ne "README.md" } |
    Sort-Object FullName |
    ForEach-Object {
        $rel = $_.FullName.Substring($Out.Length + 1).Replace('\', '/')
        $files.Add([ordered]@{
                path   = "contract/$rel"
                bytes  = $_.Length
                sha256 = (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            })
    }

$goVersion = (& go version) -join ""
$head = (& git -C $repo rev-parse --short HEAD) -join ""
$manifest = [ordered]@{
    note     = "由 scripts/record-contract.ps1 生成，不要手改；改 PC 行为后重录并同提交入库"
    recorded = (Get-Date).ToUniversalTime().ToString("yyyy-MM-dd")
    go       = $goVersion
    base     = $head
    reference_zip = [ordered]@{
        bytes  = (Get-Item $refZip).Length
        sha256 = (Get-FileHash $refZip -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    files    = $files
}
$json = $manifest | ConvertTo-Json -Depth 6
Write-Utf8 (Join-Path $Out "manifest.json") ($json + "`n")

Write-Host ("== 契约录制完成：{0} 个文件，参考 zip {1} 字节 ==" -f $files.Count, (Get-Item $refZip).Length)
exit 0
