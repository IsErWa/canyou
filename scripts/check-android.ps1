# A1-1 / A1-2 / A5-1 的机器可读门禁：真跑 Gradle 构建，再逐字节校验 APK 内的前端资产。
#
# 为什么需要它：scripts\check-kotlin.ps1 用 Kotlin 写的 Android 替身，无法表达「Java 侧
# EditText.getText() 返回 Editable」这类重载签名差异，`edit.text = "x"` 在替身里能过、
# 在真 SDK 上编译失败（STATUS.md K-54）。只有真 Gradle 构建能拦住这一类。
#
# 四项：
#   1. wrapper 交付物齐全（gradlew / gradlew.bat / gradle-wrapper.jar）
#   2. `gradlew assembleDebug` 成功，产出 app-debug.apk
#   3. APK 内 assets/webui/{templates,styles,scripts} 与 internal/webui 逐字节一致（A1-2）
#   4. 带 -Release 时再跑 `assembleRelease`（A5-1）
#
# 工具链缺失（没有 JDK 17 / Android SDK / 无法取得 Gradle 发行版）时打印 SKIP 并返回 0：
# 这是「本机没装」而不是「代码有问题」，门禁不该因此变红。缺 wrapper 文件则一律失败。
#
# 用法（Windows PowerShell 5.1）：
#   powershell -ExecutionPolicy Bypass -File scripts\check-android.ps1 [-Release]
# 退出码：0 = 通过或跳过，非 0 = 失败。

param(
    [switch]$Release
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$android = Join-Path $repo "android"

function Skip([string]$reason) {
    Write-Host ("SKIP: " + $reason)
    exit 0
}

# ---- 1. wrapper 交付物 ----
$missing = @()
foreach ($file in @("gradlew", "gradlew.bat", "gradle\wrapper\gradle-wrapper.jar", "gradle\wrapper\gradle-wrapper.properties")) {
    if (-not (Test-Path (Join-Path $android $file))) {
        $missing += $file
    }
}
if ($missing.Count -ne 0) {
    Write-Host ("android/ 缺少 wrapper 文件：" + ($missing -join "、"))
    Write-Host "wrapper 是仓库交付物，不能被忽略：没有它 A1-1 的验收命令根本跑不起来。"
    exit 1
}
Write-Host "wrapper 交付物齐全"

# ---- 2. JDK 17（AGP 8.5 要求 JDK 17；用户环境变量可能还是旧的 11） ----
function Get-JdkMajor([string]$jdkHome) {
    $java = Join-Path $jdkHome "bin\java.exe"
    if (-not (Test-Path $java)) { return 0 }
    # java -version 把版本号写到 stderr（K-28）；$ErrorActionPreference=Stop 会把它当致命错误
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $out = & $java -version 2>&1 | Select-Object -First 1
    $ErrorActionPreference = $previous
    if ("$out" -match '"(\d+)') { return [int]$Matches[1] }
    return 0
}

$jdk = $null
$candidates = @()
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$jdks = Join-Path $env:USERPROFILE ".jdks"
if (Test-Path $jdks) {
    $candidates += (Get-ChildItem $jdks -Directory | Where-Object { $_.Name -match "(17|21)" } | ForEach-Object { $_.FullName })
}
foreach ($candidate in $candidates) {
    if ((Get-JdkMajor $candidate) -ge 17) { $jdk = $candidate; break }
}
if (-not $jdk) { Skip "找不到 JDK 17 及以上（AGP 8.5 要求）" }
$env:JAVA_HOME = $jdk
Write-Host ("JAVA_HOME: " + $jdk)

# ---- 3. Android SDK ----
$sdk = $null
$localProps = Join-Path $android "local.properties"
if (Test-Path $localProps) {
    $line = Get-Content $localProps -Encoding UTF8 | Where-Object { $_ -match "^\s*sdk\.dir\s*=" } | Select-Object -First 1
    if ($line) { $sdk = ($line -replace "^\s*sdk\.dir\s*=\s*", "").Replace("\:", ":").Replace("\\", "\") }
}
if (-not $sdk -and $env:ANDROID_HOME) { $sdk = $env:ANDROID_HOME }
if (-not $sdk -and $env:ANDROID_SDK_ROOT) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk) {
    $default = Join-Path $env:LOCALAPPDATA "Android\Sdk"
    if (Test-Path $default) { $sdk = $default }
}
if (-not $sdk -or -not (Test-Path $sdk)) { Skip "找不到 Android SDK（local.properties 的 sdk.dir / ANDROID_HOME / %LOCALAPPDATA%\Android\Sdk）" }
# K-71：compileSdk 升到 35 后平台包也必须跟着换，否则 Gradle 会在配置阶段报「failed to find target with hash string android-35」
if (-not (Test-Path (Join-Path $sdk "platforms\android-35"))) { Skip ("Android SDK 里没有 platforms;android-35（compileSdk 35 需要，sdkmanager platforms;android-35）：" + $sdk) }
Write-Host ("SDK: " + $sdk)

# ---- 4. 构建 ----
# K-53：本机到 Maven Central 只有百来 KB/s 且会断流，Gradle 会卡在大依赖上。
# 这里把镜像变量透传下去；没设置就沿用默认仓库。
Write-Host ("镜像: CANYOU_MAVEN_MIRROR=" + $env:CANYOU_MAVEN_MIRROR + " CANYOU_GOOGLE_MIRROR=" + $env:CANYOU_GOOGLE_MIRROR)

$targets = @("assembleDebug")
if ($Release) { $targets += "assembleRelease" }

$ErrorActionPreference = "Continue"
Push-Location $android
try {
    foreach ($target in $targets) {
        Write-Host ("== gradlew " + $target + " ==")
        & (Join-Path $android "gradlew.bat") $target --console=plain
        $code = $LASTEXITCODE
        if ($code -ne 0) {
            Write-Host ("gradlew " + $target + " 失败，退出码 " + $code)
            exit $code
        }
    }
} finally {
    Pop-Location
    $ErrorActionPreference = "Stop"
}

# ---- 5. APK 内资产逐字节比对（A1-2） ----
$apk = Join-Path $android "app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path $apk)) {
    Write-Host ("找不到产物：" + $apk)
    exit 1
}
Write-Host ("产物 app-debug.apk: " + [Math]::Round((Get-Item $apk).Length / 1MB, 2) + " MB")

$unzip = Join-Path $repo "tools\probe\out\android-apk"
if (Test-Path $unzip) { Remove-Item $unzip -Recurse -Force }
New-Item -ItemType Directory -Force -Path $unzip | Out-Null
$copy = Join-Path $unzip "app-debug.zip"
Copy-Item $apk $copy -Force
Expand-Archive -Path $copy -DestinationPath $unzip -Force
Remove-Item $copy -Force

$assets = Join-Path $unzip "assets\webui"
if (-not (Test-Path $assets)) {
    Write-Host "APK 里没有 assets/webui：syncWebuiAssets 没有生效"
    exit 1
}
$source = Join-Path $repo "internal\webui"
$compared = 0
$bad = New-Object System.Collections.Generic.List[string]
foreach ($dir in @("templates", "styles", "scripts")) {
    Get-ChildItem (Join-Path $source $dir) -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($source.Length + 1)
        $packed = Join-Path $assets $rel
        $compared++
        if (-not (Test-Path $packed)) {
            $bad.Add("缺失 " + $rel)
        } elseif ((Get-FileHash $_.FullName -Algorithm SHA256).Hash -ne (Get-FileHash $packed -Algorithm SHA256).Hash) {
            $bad.Add("内容不同 " + $rel)
        }
    }
}
$favicon = Join-Path $assets "favicon.ico"
$compared++
if (-not (Test-Path $favicon)) {
    $bad.Add("缺失 favicon.ico")
} elseif ((Get-FileHash $favicon -Algorithm SHA256).Hash -ne (Get-FileHash (Join-Path $repo "internal\assets\favicon-128x128.ico") -Algorithm SHA256).Hash) {
    $bad.Add("内容不同 favicon.ico")
}
Write-Host ("前端资产比对：" + $compared + " 个，不一致 " + $bad.Count + " 个")
if ($bad.Count -ne 0) {
    $bad | ForEach-Object { Write-Host ("  " + $_) }
    exit 1
}

if ($Release) {
    $releaseApk = Join-Path $android "app\build\outputs\apk\release\app-release-unsigned.apk"
    if (Test-Path $releaseApk) {
        Write-Host ("产物 app-release-unsigned.apk: " + [Math]::Round((Get-Item $releaseApk).Length / 1MB, 2) + " MB（未配 keystore 时 CI 之外不签名）")
    } else {
        $found = Get-ChildItem (Join-Path $android "app\build\outputs\apk\release") -Filter "*.apk" -ErrorAction SilentlyContinue
        if (-not $found) {
            Write-Host "assembleRelease 成功但没找到 release APK"
            exit 1
        }
        $found | ForEach-Object { Write-Host ("产物 " + $_.Name + ": " + [Math]::Round($_.Length / 1MB, 2) + " MB") }
    }
}

Write-Host "Android 构建检查通过"
exit 0
