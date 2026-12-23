# A3-1 / A3-2 / A3-5 / A3-6 的桌面验证：真起服务跑「服务生命周期」，再验权限分档与 SAF 路径映射。
#
# 步骤：编译 android 源码 + kotlin-stub + kotlin-appcheck → 运行 AppCheck → 透传退出码与日志。
#
# 覆盖：配置校验文案（空目录 / 空端口 / 非法端口 / 上传目录）、启停与端口释放、配置落盘回读、
# 设密码后的密码页与自身免密登记（/gate/unlock + X-Device-ID）、打包模式与限速热更新、
# 30/33/34 的权限分档、SAF 树 URI 的 primary/SD 卡/中文/越界/坏转义等用例。
# WebView 桥接与通知栏属于平台调用，只能靠编译与真机手测（A4-4），不在本脚本范围内。
#
# 用法： powershell -ExecutionPolicy Bypass -File scripts\check-app.ps1
# 退出码：0 = 全部断言通过，非 0 = 有失败项（失败明细已打印）。

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $repo "tools\probe\out"
$a0 = Join-Path $outRoot "a0"
New-Item -ItemType Directory -Force -Path $a0 | Out-Null

# 1. 与 check-kotlin.ps1 相同的 kotlinc / JDK 定位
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

# 2. 探针与 android 源码一起编译（同一编译单元，签名不匹配会当场失败）
$classes = Join-Path $outRoot "appcheck"
$sources = @(
    (Join-Path $repo "android\app\src\main\java"),
    (Join-Path $repo "tools\probe\kotlin-stub"),
    (Join-Path $repo "tools\probe\kotlin-appcheck")
)
$ErrorActionPreference = "Continue"
& $kotlinc $sources -d $classes -jvm-target 17 -language-version 1.9 -api-version 1.9 *>&1 |
    ForEach-Object { Write-Host $_ }
$compileExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($compileExit -ne 0) {
    Write-Host "AppCheck 编译失败，退出码 $compileExit"
    exit $compileExit
}

# 3. 真起服务：夹具目录落在 tools\probe\out 下
$stdlib = Join-Path (Split-Path -Parent (Split-Path -Parent $kotlinc)) "lib\kotlin-stdlib.jar"
if (-not (Test-Path $stdlib)) {
    Write-Host "未找到 kotlin-stdlib: $stdlib"
    exit 2
}
$work = Join-Path $a0 "appcheck"
$log = Join-Path $a0 "appcheck.log"
Push-Location $repo
$ErrorActionPreference = "Continue"
& "$env:JAVA_HOME\bin\java.exe" -cp "$classes;$stdlib" probe.AppCheckKt $work 2>&1 |
    ForEach-Object { "$_" } | Set-Content -Path $log -Encoding utf8
$runExit = $LASTEXITCODE
$ErrorActionPreference = "Stop"
Pop-Location

Get-Content $log | ForEach-Object { Write-Host $_ }
if ($runExit -ne 0) {
    Write-Host "App 外壳检查失败，退出码 $runExit"
    exit $runExit
}

# 4. 产物接线（A3-2 / A3-4）：清单、依赖、主题、八条桥接的落点。
#    这些是“产物装配”，桌面 JVM 跑不到；但装错一项就会在真机上表成“服务起不来/文件选不了”。
$wiringFailures = 0
function Assert-Wired([string]$name, [bool]$ok, [string]$detail = "") {
    if ($ok) {
        Write-Host "check ok: $name"
    } else {
        $script:wiringFailures++
        Write-Host "check FAIL: $name | $detail"
    }
}
$manifestText = Get-Content (Join-Path $repo "android\app\src\main\AndroidManifest.xml") -Raw
Assert-Wired "清单：所有文件访问" ($manifestText.Contains("android.permission.MANAGE_EXTERNAL_STORAGE"))
Assert-Wired "清单：通知权限" ($manifestText.Contains("android.permission.POST_NOTIFICATIONS"))
Assert-Wired "清单：前台服务类型权限" ($manifestText.Contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))
Assert-Wired "清单：specialUse 类型" ($manifestText.Contains('android:foregroundServiceType="specialUse"'))
Assert-Wired "清单：划掉任务不杀服务" ($manifestText.Contains('android:stopWithTask="false"'))
Assert-Wired "清单：服务注册" ($manifestText.Contains('.app.ShareService'))
Assert-Wired "清单：工作区 Activity" ($manifestText.Contains('.app.WorkspaceActivity'))
Assert-Wired "清单：入口 Activity" ($manifestText.Contains('.app.MainActivity') -and $manifestText.Contains("android.intent.category.LAUNCHER"))
Assert-Wired "图标：桌面同源自适应启动图标" ($manifestText.Contains('android:icon="@mipmap/ic_launcher"') -and $manifestText.Contains('android:roundIcon="@mipmap/ic_launcher"') -and (Test-Path (Join-Path $repo "android\app\src\main\res\mipmap-anydpi\ic_launcher.xml")) -and (Test-Path (Join-Path $repo "android\app\src\main\res\drawable-nodpi\ic_launcher_foreground.png")))
$shareServiceText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\ShareService.kt") -Raw
Assert-Wired "图标：共享通知使用静态品牌标识" ($shareServiceText.Contains('setSmallIcon(R.drawable.ic_stat_canyou)') -and -not $shareServiceText.Contains('stat_sys_download') -and (Test-Path (Join-Path $repo "android\app\src\main\res\drawable-nodpi\ic_stat_canyou.png")))
Assert-Wired "清单：明文 HTTP（局域网无 TLS）" ($manifestText.Contains('android:usesCleartextTraffic="true"'))
$gradleText = Get-Content (Join-Path $repo "android\app\build.gradle.kts") -Raw
Assert-Wired "构建：Custom Tabs 依赖" ($gradleText.Contains("libs.androidx.browser"))
Assert-Wired "构建：favicon 进 assets" ($gradleText.Contains("favicon-128x128.ico"))
$versionsText = Get-Content (Join-Path $repo "android\gradle\libs.versions.toml") -Raw
Assert-Wired "构建：androidx-browser 版本条目" ($versionsText.Contains("androidx-browser"))
$themeText = Get-Content (Join-Path $repo "android\app\src\main\res\values\themes.xml") -Raw
Assert-Wired "主题：Light（不跟随系统深色自动反色）" ($themeText.Contains("Theme.Material.Light.NoActionBar"))
[xml]$themeXml = $themeText
$panelTheme = $themeXml.resources.style | Where-Object { $_.name -eq "Theme.Canyou" }
Assert-Wired "主题：面板光标与选中态统一蓝色" (($panelTheme.item | Where-Object { $_.name -eq "android:colorAccent" }).'#text' -eq "#285BDB" -and ($panelTheme.item | Where-Object { $_.name -eq "android:colorControlActivated" }).'#text' -eq "#285BDB")
$mainText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\MainActivity.kt") -Raw
$textsText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\Texts.kt") -Raw
Assert-Wired "权限：通知被拒有可读提示" ($mainText.Contains("onRequestPermissionsResult") -and $mainText.Contains("MSG_NOTIFY_OFF") -and $textsText.Contains("MSG_NOTIFY_OFF"))
Assert-Wired "面板：底部页签分页（主页/设置/限速）" ($mainText.Contains("buildTabBar") -and $mainText.Contains("selectTab") -and $textsText.Contains("TAB_SETTINGS") -and $textsText.Contains("TAB_BANDWIDTH"))
Assert-Wired "面板：连接中心分组与真实二维码" ($mainText.Contains("Texts.GROUP_CONNECT") -and $mainText.Contains("Texts.GROUP_DIRECTORIES") -and $mainText.Contains("Texts.GROUP_CONNECTION") -and $mainText.Contains("QrCode.bitmap(address())"))
Assert-Wired "面板：无滚动容器并按实际窗口测量" (-not $mainText.Contains("ScrollView") -and $mainText.Contains("override fun onMeasure") -and $manifestText.Contains('android:windowSoftInputMode="adjustResize"'))
Assert-Wired "面板：完整地址同行展示" ($mainText.Contains('urlText.text = address()') -and $mainText.Contains('urlText.setSingleLine(true)'))
$workspaceText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\WorkspaceActivity.kt") -Raw
Assert-Wired "桥接 1/7：did 注入 localStorage" ($workspaceText.Contains("localStorage.setItem"))
Assert-Wired "桥接 2：没有 force-dark 调用" (-not $workspaceText.Contains("setForceDark"))
$nightThemeText = Get-Content (Join-Path $repo "android\app\src\main\res\values-night\themes.xml") -Raw
Assert-Wired "桥接 2：工作区窗口主题 DayNight（K-65）" ($manifestText.Contains('@style/Theme.Canyou.Workspace') -and $themeText.Contains("Theme.DeviceDefault.DayNight"))
Assert-Wired "桥接 2：深浅色状态栏图标各一份" ($themeText.Contains("windowLightStatusBar") -and $nightThemeText.Contains("windowLightStatusBar"))
Assert-Wired "桥接 3：文件选择" ($workspaceText.Contains("onShowFileChooser"))
Assert-Wired "桥接 4：下载接管" ($workspaceText.Contains("setDownloadListener") -and $workspaceText.Contains("X-Device-ID"))
$postText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\PostDownload.kt") -Raw
Assert-Wired "桥接 4：打包下载（POST）改走原生" ($workspaceText.Contains("addJavascriptInterface") -and $workspaceText.Contains("postDownload"))
Assert-Wired "桥接 4：原生只接 /zip" ($postText.Contains('pathOnly != "/zip"'))
Assert-Wired "桥接 4：拦截脚本装在 form.submit 上" ($postText.Contains("HTMLFormElement.prototype.submit"))
Assert-Wired "桥接 5：Custom Tabs" ($workspaceText.Contains("CustomTabsIntent"))
$linksText = Get-Content (Join-Path $repo "android\app\src\main\java\com\iserwa\canyou\app\BrowserLinks.kt") -Raw
Assert-Wired "桥接 5：a.blank 点击转原生（target=_blank 会被 WebView 丢弃，K-69）" ($workspaceText.Contains("BrowserLinks.clickScript()") -and $workspaceText.Contains("fun openExternal") -and $linksText.Contains("classList.contains('blank')") -and $linksText.Contains("preventDefault") -and $linksText.Contains("CanyouNative.openExternal"))
Assert-Wired "桥接 6：返回键先关面板" ($workspaceText.Contains("onBackPressed") -and $workspaceText.Contains("canyouLayout.close"))
Assert-Wired "桥接 8：固定本机地址" ($workspaceText.Contains("127.0.0.1"))
if ($wiringFailures -ne 0) {
    Write-Host "App 产物接线检查失败: $wiringFailures 项"
    exit 1
}
exit 0
