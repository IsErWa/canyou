# 平台差异清单（PC / Android）

> 一句话：**网页前端只有一份，服务端是两套独立内核**。PC 用 Go，安卓用纯 Kotlin；
> 两边在 HTTP / WebSocket / ZIP 层面要逐字节一致（由 [`contract/`](../../contract/README.md) 守着），
> 差异只允许出现在「平台本身决定的」那一层，逐条列在下面。
> 方案与任务见 [`PLAN.md`](./PLAN.md)，执行状态见 [`STATUS.md`](./STATUS.md)。

## 1. 内核与依赖

| 维度 | PC（Windows） | Android | 是否影响行为 |
| --- | --- | --- | --- |
| 语言 / 运行时 | Go 1.22，静态编译 | Kotlin 1.9 on JVM（ART），无 Go、无 CGO/NDK | 否 |
| HTTP 服务 | 标准库 `net/http` | 自写（`net/HttpServer`） | 否，报文由 `tools/probe` 对拍 54/54 |
| WebSocket | `gorilla/websocket` | 自写（`ws/WsConn`） | 否，102 项双向互通 |
| ZIP | 标准库 `archive/zip` | 自写（`zip/ZipStreamWriter`） | 否，store 模式逐字节一致 |
| 前端资产 | `go:embed` 打进 EXE | 构建期 `syncWebuiAssets` 拷进 `assets/webui` | 否，同一份源文件 |
| 二维码 | `skip2/go-qrcode` | ZXing `core`（纯 Java，无 CameraX） | 否，只影响出图库 |
| UI 依赖 | Win32 原生控件（winc） | 平台 `Theme.Material` 主题 + 自绘控件（`NumericEdit`/`IPCombo` 等）；未引入 `material-components`，也未用 Compose（PLAN Phase 1 的「Views + Material」按平台主题落地，省体积） | 否 |

## 2. 存储与路径

| 维度 | PC | Android | 说明 |
| --- | --- | --- | --- |
| 数据库 | bbolt（键值分桶） | Android SQLite（schema 照旧移植，`user_version` 闸门一致） | 语义一致，**数据文件不能互换** |
| 数据库位置 | 用户运行数据目录 | App 私有目录 | 换机/重装不保留 |
| 共享目录 | 任意本地路径，直接读写 | 任意路径，但需要 **所有文件访问权限**；目录经 SAF 树 URI 转换成真实路径 | 未授权时面板提示去系统设置 |
| 配置 | `config.json`（`MarshalIndent` 字节形状固定） | 同名同形状，落在 App 私有目录 | 对拍 140 行一致 |

## 3. 权限与后台存活

| 维度 | PC | Android |
| --- | --- | --- |
| 服务存放 | 窗口进程内，关窗即停 | 前台服务 `specialUse`，常驻通知（地址 + 在途传输数） |
| 后台 | 最小化即继续运行 | AOSP 上划掉任务卡片**不**停服务（`stopWithTask=false`），系统回收后回到 App 自动恢复（`START_STICKY`）；**三星 One UI 8 实测把划卡升级为强制停止（`MARs #2`），进程与前台服务会一起消失**，重进 App 自恢复，见 K-74 |
| 授权 | 无系统权限概念 | 通知（13+）、所有文件访问（11+）、前台服务（14+）三项按版本分档申请；三星的 SAF 不允许直接选 `Download` 根目录，需选子目录 |
| 防火墙 | 首次启动可能弹 Windows 防火墙 | 无；但系统省电与 Doze 会限制后台网络：息屏进入 Doze 后进程与前台服务仍在、端口却不可达（K-75），需在系统设置里把 Canyou 设为「不受限制 / 不优化电池」，或保持充电/屏幕常亮 |

## 4. 浏览器相关（页面内行为）

| 场景 | PC 浏览器 | Android 内嵌 WebView / 外部浏览器 |
| --- | --- | --- |
| 打开页面 | 系统默认浏览器 | `WorkspaceActivity` 的 WebView，固定走 `127.0.0.1:<端口>` |
| PDF / HTML / 文本预览 | 新标签页 | Custom Tabs（系统浏览器），因为 WebView 不适合承载下载型实体 |
| 图片 / 视频 / 音频预览 | 页面内弹窗 | 同左（页面内） |
| 下载 | 浏览器下载 | 单文件 `<a download>` 交 `DownloadManager`（自动带 `X-Device-ID` 头，store 模式能显示百分比）；打包下载是 `POST /zip` 表单，WebView 无法落盘 POST 响应，改由注入脚本拦 `form.submit()` → `CanyouNative.postDownload` 原生 POST 流式写公共下载目录（K-63）。服务端仍是同一个 `POST /zip`，契约不变 |
| 上传 | 文件选择框 | `onShowFileChooser` → 系统文件选择器（SAF） |
| 返回键 | 浏览器后退 | 先关面板（`dialog[open]` / `canyouLayout.close()`），再 `goBack()` |
| 深色模式 | 跟随浏览器 | 页面自带浅/深/跟随系统；WebView **不**启用 `setForceDark`，而是把工作区窗口挂 `android:Theme.DeviceDefault.DayNight`（`Theme.Canyou.Workspace`），让 `prefers-color-scheme` 能拿到系统值（K-65）；控制面板仍固定浅色 |

## 5. 控制面板

| 差异点 | 说明 |
| --- | --- |
| 外观 | PC 是 Win32 原生控件；安卓是程序化原生 Views「连接中心」：`#F7F8FB` 页底、独立浅蓝服务状态条、纵向扫码白卡与同款白卡的目录快捷入口；设置按目录/连接分组，限速按单客户端/所有客户端分为双列卡片，打包模式为单选行；零阴影零渐变，无 material/Compose 依赖。面板固定浅色，窗口/系统栏同底色；输入光标、选中态及 IP 弹窗统一 `#285BDB` 蓝色，WebView 工作区不变 |
| 导航 | PC 单窗口从上到下依次排开；安卓底部三页签：主页（状态/地址/二维码/启停/复制/浏览器打开/目录入口）、设置（目录/上传目录/IP/端口/密码）、限速（四项限速/保存/打包模式）。68dp 白底导航以浅蓝底标识当前页，三页均无滚动容器；按实际可用宽高压缩留白、缩放二维码，横向宽屏改为分栏，短窗口隐藏装饰标题与辅助说明，保留输入和操作；保存按钮紧随打包选项，键盘使用 `adjustResize`，旋转后保持当前页。主页完整 `http://IP:端口` 单行自适应字号 |
| 图标 | 应用启动图标复用桌面 `internal/assets/favicon-128x128.ico` 原图，转换为带安全留白的 Android 自适应图标，背景色 `#EAF6F6`；共享服务常驻通知使用同源静态单色图形，不再借用「正在下载」动态图标。真实文件下载仍使用系统下载进度/完成图标 |
| 字段 | 逐项对应：查看目录、上传目录、IP、端口、访问密码、启停、复制地址、浏览器打开、四项限速、打包模式、二维码 |
| 文案 | 与 `internal/desktop/text.go` **同字**（`Texts.kt`，28 条断言）；底部页签、分组标题与辅助说明是安卓独有文案，不进同字对比 |
| 端口变更 | 与 PC 一致：运行中改端口需重启服务 |
| 打开工作区 | PC 是「浏览器打开」交给系统浏览器；安卓是应用内 `WorkspaceActivity` |
| 最小化 / 托盘 | 安卓无托盘概念；退出应用即停止服务（除非被系统回收后重进） |

## 6. 构建与发布

| 维度 | PC | Android |
| --- | --- | --- |
| SDK 级别 | 无（Windows 桌面） | `minSdk 29` / `compileSdk 35` / `targetSdk 35`（AGP 8.5.2 对 35 只告警；Android 15 的强制 edge-to-edge 用 `windowOptOutEdgeToEdgeEnforcement` 关闭，见 `STATUS.md` K-71） |
| 构建 | `build.bat` + `scripts/build.bat` | `gradle :app:assembleRelease`（Gradle 8.7 + AGP 8.5 + JDK 17） |
| 版本注入 | `scripts/stamp_version.ps1` 写 `versioninfo.json` | `scripts/android_version.ps1` 写 `android/version.properties`（同一套归一规则，11 个样本对拍） |
| 版本号 | 文件版本四段 + 字符串版本 | `versionName`（= PC 的 `ProductVersion`）+ `versionCode`（`major*1e6 + minor*1e3 + patch`） |
| 产物 | `dist/bin/Canyou-<VER>.exe`（单文件） | `dist/Canyou-android-<releaseVersion>.apk`（单 APK，无 ABI 分包） |
| 签名 | 无需 | `CANYOU_KEYSTORE` 等四个环境变量；keystore 不入库 |
| 分发 | GitHub Releases（双击 EXE 运行） | GitHub Releases（侧载 APK：`adb install` 或文件管理器，首次须允许「安装未知来源应用」）；F-Droid 会因 `MANAGE_EXTERNAL_STORAGE` 拒绝收录 |
| CI | `.github/workflows/release.yml`（tag `v*`） | `.github/workflows/android.yml`（tag `v*-android`，先跑契约再出包） |

## 7. 明确不做的差异

以下这些**不允许**因为平台不同而变：

- 访问密码的判定与错误码（403 / 500 语义、`check` 不新增记录）；
- 设备标识规则（8–64 位小写十六进制）、名称 1–32 rune、8 种头像色；
- 聊天事件类型与字段名、已读水位线、隐藏 tombstone、保留条数；
- 下载记录的三类三态、preview 5 分钟合并窗口、保留条数默认 0；
- 限速双层同时生效、上下行独立、0 为不限，以及哪些接口豁免；
- zip 条目命名、跳过 symlink、`zip32Limit` / `zipMaxRecords` 触发时降级 deflate；
- 上传的 2 GB 上限、`name(1).ext` 递增、非法文件名拒绝、成功后无残留；
- 目录列表的穿越防护、文件夹优先与修改时间排序、`%.1f` 银行家舍入、JSON 转义。

这些全部由 `contract/` + `scripts/check-contract.ps1` 的漂移守卫与双端对拍覆盖；
任何一条被发现与 PC 不一致，都算**安卓侧的 bug**，而不是「平台差异」。
