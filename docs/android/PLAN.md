# Canyou 安卓原生版执行计划

> 本文件是安卓版执行计划的**仓库内权威版本**。方案最初由 Qoder 计划工具生成（2026-11-30，从 `go-pc` HEAD `bcb9279` 切出 `android`），落地至此文件后，后续所有方案修订**只改本文件**，不再回写任何 IDE 缓存。
>
> 执行状态见 [`STATUS.md`](./STATUS.md)，冷启动接手流程见仓库根 [`AGENTS.md`](../../AGENTS.md)。

## 1. 目标与定位

安卓版是**独立内核**的 Canyou 客户端：手机自己跑 HTTP 服务，其他设备用浏览器访问，与 PC 版职责完全对齐（共享目录、上传、聊天、下载记录、门禁、限速、打包模式、二维码）。

- App 与 PC 之间**不做任何对接**，无跨端协议、无配对。
- 硬约束：两端**页面功能与样式必须一致**。允许平台差异导致的逻辑不同（权限、前台服务、目录选择），不允许 UI 分叉。
- 达成手段：`internal/webui/{templates,styles,scripts}` 作为单一事实来源，Gradle 构建期同步进 APK assets，由 WebView 加载 `http://127.0.0.1:<端口>/`。

## 2. 决策汇总

| 项 | 选择 | 依据 |
| --- | --- | --- |
| 分支 | 从 `go-pc`（HEAD `bcb9279`）切 `android`，标签 `v<x>-android` | 不含 Go 内核，`go-android` 会误导 |
| 服务栈 | Kotlin + **自写最小 HTTP 层**（`ServerSocket` + 线程池），不引入 Ktor / NanoHTTPD | 体积与语义完全可控 |
| 行为保真度 | **全量对齐 PC**，含 store 打包模式的精确 `Content-Length` 与浏览器百分比进度 | 已确认 |
| 存储 | **Android 内置 SQLite**，schema 照 `git show 9b79629^:internal/storage/sqlite.go` 移植 | bbolt 无 JVM 绑定；旧 Go SQLite 实现是现成规格，零额外 APK 体积 |
| 前端 | `internal/webui/{templates,styles,scripts}` 单一事实来源，构建期同步到 assets | 保住「前端基本一致」这条硬约束 |
| 文件权限 | `MANAGE_EXTERNAL_STORAGE`（全文件访问），侧载 + 国内商店，不上 Google Play | `os` 级文件遍历语义可与 PC 完全一致，`share` 层无需抽象 |
| 体积预估 | 6–10 MB（无 Go `.so`、无 Compose、无 Ktor；纯 JVM 故**单 APK 通吃全 ABI**） | 纯 Kotlin 路线的实际收益 |
| 执行文档 | 计划与状态落进仓库：`AGENTS.md`、`docs/android/PLAN.md`、`docs/android/STATUS.md` | 不绑定单一 AI 工具，换 Agent 可接手 |

## 3. 移植面（实测数据，非估算）

2026-11-30 在 `go-pc` 上量得：

| 包 | 体积 | 说明 |
| --- | --- | --- |
| `share` | 33 KB | 最容易翻车的一块，见 §6.2 |
| `storage` | 38 KB | 按旧 SQLite 版本移植，非 bbolt |
| `chat` | 16 KB | 含 WS 与事件协议 |
| `gate` | 10 KB | 门禁 |
| `bandwidth` | 9 KB | 令牌桶 |
| `config` | 6 KB | 配置 |
| `server` | 6 KB | 路由装配 |
| `webui` | 3 KB | 渲染与内联注入 |
| `device` | 3 KB | 设备名/头像色规则 |
| `netinfo` | 2 KB | 局域网地址探测 |
| `assets` | 0 | 仅 favicon |
| **合计** | **126 KB / 18 文件** | 另有测试 162 KB / 20 文件 |

不可移植、安卓侧全新：`internal/desktop` 77 KB / 15 文件（纯 winc Win32）。

前端资产：`styles` 5 文件 33 KB + `scripts` 10 文件 93 KB + `templates` 4 文件 18 KB = **144 KB**，零改动复用。

## 4. 跨端唯一契约

两端只剩两个共享物，其余完全独立：

1. **前端资源**：上述 144 KB。
2. **API 契约**：`/`（目录页）、`/gate`、`/gate/check`、`/gate/unlock`、`/gate/theme`、`/api/list`、`/api/downloads`、`/upload`、`/zip`、`/ws/chat`、`/favicon.ico`。

新建顶层 `contract/` 目录存放由 PC 版录制的事实标准：响应 JSON 形状、`/zip` 的字节级产物、`/ws/chat` 的事件序列。CI 用同一组 fixtures 分别驱动 Go 服务端与 Kotlin 服务端并 diff。

**这是这条路能走下去的前提。** 没有它，两端行为会在三个月内悄悄分叉，而「样式一致」这条硬约束就名存实亡。

## 5. 任务编号表

任务 ID 形如 `A<Phase>-<n>`。`STATUS.md` 的状态看板逐条引用；提交信息带 `[A2-3]` 前缀。粒度以「一条可独立回滚的提交」为准。

### Phase 0 技术探针

| ID | 任务 | 产出 | 验收 |
| --- | --- | --- | --- |
| A0-1 | zip store 精确长度探针 | JVM 侧最小 zip 写入器 + 对比夹具 | store 产物与 Go 除时间戳外逐字节 diff 为空，且 `Content-Length` == 实际下发字节；deflate 只校验可解压与条目一致（`STATUS.md` K-9） |
| A0-2 | 自写 HTTP 层边界探针 | `HttpServer` 原型 | `Range`/206/`If-Range`/`HEAD`/keep-alive/chunked/multipart（boundary 跨 buffer）全部通过；2 GB 上限生效 |
| A0-3 | RFC6455 服务端探针 | WS 握手与帧编解码原型 | 与现有前端 `chat.js` 真实连通，含掩码、分片、ping/pong、自定义关闭码 |
| A0-4 | 探针结论归档 | 写回 `STATUS.md` | 三项各自 `done` 或记录退路 |

### Phase 1 工程骨架

| ID | 任务 | 产出 | 验收 |
| --- | --- | --- | --- |
| A1-1 | Gradle/AGP 工程与目录骨架 | `android/` 可编译空壳；`minSdk 29` / `compileSdk 35` / `targetSdk 35`（Spec Phase 1） | `./gradlew assembleDebug` 通过，`aapt dump badging` 的 `targetSdkVersion` 为 35 |
| A1-2 | webui 资产同步任务 | Gradle task 拷 `templates/styles/scripts` → assets | 产物内文件与源一致，源目录零改动 |
| A1-3 | 源码分层包结构 | `net/zip/ws/store/api/app` 六包 | 包内无循环依赖 |
| A1-4 | 二维码依赖 | ZXing `core`（纯 Java，约 0.5 MB） | 不引入 AndroidX Camera 相关 artifact |

### Phase 2 服务端移植（约占总工作量 60%）

| ID | 任务 | 对应 Go 来源 |
| --- | --- | --- |
| A2-1 | `HttpServer`/`HttpRequest`/`HttpResponse` | `net/http` 用量的最小子集 |
| A2-2 | `MultipartStream` 流式解析 | `share/upload.go` |
| A2-3 | `RangeSpec` 与静态文件服务（`ETag`/`Last-Modified`/`Accept-Ranges`） | `share/download.go` |
| A2-4 | `TokenBucket` 双层限速 | `bandwidth/*` |
| A2-5 | `ZipStreamWriter`（store/deflate、zip64 边界、补零） | `share/zip.go` |
| A2-6 | `ListApi` | `share/listing.go` |
| A2-7 | `ZipApi` + 下载记录接入 | `share/zip.go` + `storage/downloads.go` |
| A2-8 | `UploadApi` | `share/upload.go` |
| A2-9 | `DownloadsApi` + `DownloadRecorder` | `storage/downloads.go` |
| A2-10 | SQLite 打开与迁移 | `git show 9b79629^:internal/storage/*.go` |
| A2-11 | `GateApi` | `gate/gate.go` |
| A2-12 | `DeviceRules` | `device/device.go` |
| A2-13 | `ChatRoom` + WS 集成 | `chat/chat.go` |
| A2-14 | `AppConfig` | `config/config.go` |
| A2-15 | `NetInfo` | `netinfo/netinfo.go` |
| A2-16 | `IndexRenderer`（内联注入 + 迷你模板） | `webui/render.go` + `embed.go` |

### Phase 3 安卓外壳

| ID | 任务 | 产出 |
| --- | --- | --- |
| A3-1 | `ShareService` 前台服务 | `specialUse` 类型、常驻通知、`stopWithTask=false` |
| A3-2 | 权限流程 | 通知、全文件访问、前台服务权限分版本处理 |
| A3-3 | `MainActivity` 控制面板 | 字段与 PC 一一对应 |
| A3-4 | `WorkspaceActivity` WebView 桥接 | §6.4 全部 8 条 |
| A3-5 | App 自身免密登记 | 调 `/gate/unlock` + 预置 `did` |
| A3-6 | SAF 树 URI → 真实路径 | `primary:Download` → `/storage/emulated/0/Download` |

### Phase 4 一致性验收

| ID | 任务 | 产出 |
| --- | --- | --- |
| A4-1 | 录制 `contract/` fixtures | Go 侧事实标准（不改 PC 业务代码路径） |
| A4-2 | 双端 diff 回归 | 同一组用例分别打 Go / Kotlin 并 diff |
| A4-3 | 浏览器矩阵 | Chrome、Edge、Safari |
| A4-4 | 真机手测清单 | §6.5 全表，记录机型与 Android 版本 |
| A4-5 | PC 侧回归守卫 | `go test ./...`、`go vet ./...`、`tests/integration` 全绿 |

### Phase 5 构建与发布

| ID | 任务 | 产出 |
| --- | --- | --- |
| A5-1 | `assembleRelease` 与版本注入 | `Canyou-android-<VER>.apk`，沿用 `scripts/stamp_version.ps1` 归一规则 |
| A5-2 | `.github/workflows/android.yml` | tag `v*-android` 触发，`release.yml` 完全不动 |
| A5-3 | keystore 与签名 | keystore 不入库 |

### Phase 6 文档

| ID | 任务 | 产出 |
| --- | --- | --- |
| A6-1 | 两个 README 同步 | 系统要求、技术栈、项目结构、安卓小节（中英一致） |
| A6-2 | 平台差异清单 | 明确安卓是独立内核并列差异 |
| A6-3 | 截图 | 遵循匿名化约束 |

## 6. 各阶段实现要点

### 6.1 Phase 0（先做，一周内出结论）

三个最贵且最容易翻车的点必须**先证明能对齐**再铺开写业务。三项均可用 JDK 17 以纯 JVM 方式跑通，**不需要 Android SDK**（本机工具链实测见 `STATUS.md` K-8）：

1. **zip store 精确长度** —— 见 §6.2 第一行；PC 版 store 模式不允许长度偏差，缺文件时按声明大小补零。验收分两档：store 要求字节级对齐，deflate 只要求结构合法与内容一致（原因见 `STATUS.md` K-9）。
2. **自写 HTTP 层边界** —— `Range`/206/`If-Range`/`HEAD`/keep-alive/`Transfer-Encoding: chunked`/multipart 流式解析（含 boundary 跨 buffer 拼接）、2 GB 上限、`Accept-Ranges` 与限速共存。
3. **RFC6455 服务端** —— 握手 `Sec-WebSocket-Accept`、掩码、分片、ping/pong、close 帧，含 `chat.go` 在服务关闭时发送的自定义关闭码。

任一探针不通过的退路：仅该层引入现成库（例如只做 WS 的轻量实现），其余仍自写；整体不可行则回退「Go 编成 `.aar` + WebView」方案（该方案评估已存档于本次会话记录，未入库）。

### 6.2 Phase 2 语义清单（逐条来自现有代码，不可改）

| Go 来源 | Kotlin 目标 | 不能改的语义 |
| --- | --- | --- |
| `share/listing.go`（`os.ReadDir`、排序） | `ListApi` | `path.Clean("/"+p)` 的穿越防护；文件夹优先 + 修改时间排序；JSON 字段名与 `listingItem` tag 一致 |
| `share/zip.go`（`filepath.Walk` 起） | `ZipApi` + `ZipStreamWriter` | 条目以 `base`（当前查看目录）为根命名；跳过 symlink；帧开销常量 30/46/22/16/9；`zip32Limit=0xFFFFFFFF`、`zipMaxRecords=1<<16-1` 触发时本单降级 deflate；zip 名 `Canyou-yyyyMMdd-HHmmss.zip`；store 必须写满声明字节数 |
| `share/upload.go` | `UploadApi` | 单次 2 GB；内存缓冲超限转临时文件；`name(1).ext` 递增改名；非法文件名拒绝；成功后目录与临时目录都必须无残留 |
| `share/download.go` + `storage/downloads.go` | `DownloadsApi` + `DownloadRecorder` | `file`/`zip`/`preview` 三类；`running`/`done`/`aborted` 三态；preview 5 分钟合并窗口；按 `did` 分区；保留 0–100000 默认 0；单次拉取 200 上限 500；`X-Device-ID` 头；进行中记录不可删 |
| `bandwidth/*` | `TokenBucket` | per-IP 与 total 双层同时生效、上下行独立、0 为不限；上传含 multipart 表单开销计额；ZIP 按实际下发字节计额；聊天、门禁、目录页、目录查询、下载记录接口豁免 |
| `chat/chat.go` | `ChatRoom` | 事件类型与字段名逐一对应（`welcome`/`message`/`presence`/`renamed`/`recolored`/`hidden`/`deleted`/`visible`/`read`/`retention`/`error`）；批量 1–200 条；删除仅限本人消息并广播；隐藏为设备级 tombstone；已读水位线只增不减；全局保留默认 1000 上限 10000；本机可见默认 200 |
| `gate/gate.go` | `GateApi` | SHA-256 hex + 常量时间比较；密码错 403、库错 500 且不得虚报成功；`check` 不新增记录；`theme` 不补建设备；授权缓存与库为准 |
| `device/device.go` | `DeviceRules` | 8 种头像色；名称 1–32 rune 且去控制字符；`did` 为 8–64 位小写十六进制；`WithIPTail` 的 IPv4 尾段追加与剥旧尾缀 |
| `9b79629^:internal/storage/*.go` | `store/` | 照旧 SQLite schema 与迁移建表：`allowed_devices(id AUTOINCREMENT, did UNIQUE, name, authorized_at, color DEFAULT -1, theme CHECK IN dark/light/system)`；`busy_timeout=3000`；单写者；`user_version` 做版本拦截并保留「数据库版本较新」的拒绝语义 |
| `config/config.go` | `AppConfig` | 默认端口 8080、限速四项默认 10 MB/s、`zip_mode` 默认 store 且非法值归一、密码明文 + 哈希并存；路径改到 App 私有目录 |
| `netinfo/netinfo.go` | `NetInfo` | 用 `ConnectivityManager` + `NetworkInterface`；优先 `wlan0`/`ap0`/`swlan0`/`rndis0`，排除 `dummy0`/`ifb*`/`tun*`/`p2p0`/`rmnet*` |
| `webui/render.go` + `embed.go` | `IndexRenderer` | **CSS/JS 是内联注入 HTML 的，不是 `<link>`/`<script src>`**；白名单与顺序照 `render.go` 顶部两张表（`theme-bootstrap.js` 必须最先）；模板只需支持极小子集（`{{define}}`/`{{template}}`/`{{if .CanChat}}`/四个字段/`{{style}}`/`{{script}}`）；`files.html` 走 HTML 转义语义（`ClientIP` 进属性、`Version` 进文本），`gate.html` 走纯文本语义 + `safeInternalTarget` 防开放重定向 + `jsonString` 把 `<` 转成 `<` |

> 表内若出现行号仅为定位提示，实现时以符号名为准 —— PC 侧改动会让行号漂移。

### 6.3 Phase 3 外壳

- `ShareService` 前台服务：`foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；常驻通知显示访问地址与传输中数量；`stopWithTask=false`；被杀后重进 App 自动恢复。
- 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`POST_NOTIFICATIONS`（33+）、`FOREGROUND_SERVICE_SPECIAL_USE`（34+）、`MANAGE_EXTERNAL_STORAGE`（Android 11+ 用 `Environment.isExternalStorageManager()` 判断并跳 `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`；API 29 退回 `READ_EXTERNAL_STORAGE`）。
- 控制面板字段与 PC 一一对应：查看目录、上传目录、IP 下拉、端口、访问密码、启停、复制地址、浏览器打开、传输限速四项、打包模式切换、二维码。
- 目录选择：SAF 树 URI 转真实路径；因已有全文件访问权，直接喂给文件 API，`share` 语义不需抽象。

### 6.4 WebView 桥接（8 条全为必做，否则页面功能不一致）

1. `setDomStorageEnabled(true)` —— `identity.js` 把设备指纹 `did` 存 localStorage，不开则每次刷新换设备身份。
2. 不启用 `setForceDark`，沿用页面自带的深/浅/跟随系统。
3. `onShowFileChooser` —— 否则点「上传文件」无反应。
4. `setDownloadListener` 转 `DownloadManager`（链接已带 `?did=`，store 模式有 `Content-Length` 故能显示百分比）。
5. `shouldOverrideUrlLoading` 把新标签页预览（PDF/HTML/文本）导向 Custom Tabs。
6. 返回键先关面板再 `goBack()`。
7. App 自身免密：服务启动后用配置里的明文密码调 `/gate/unlock` 为自身 `did` 登记，再把 `did` 预置进 WebView localStorage，避免设密码后卡在门禁页。
8. WebView 固定走 `127.0.0.1:<port>`，与其他设备同一代码路径。

### 6.5 Phase 4 真机手测清单

大目录列表响应；zip 在 store 与 deflate 下的进度差异；限速双层生效；手机上传落盘与去重；聊天收发、删除本机消息、未读角标、断线重连；下载记录写入、筛选、删除、清空、保留条数；门禁密码登记与免密进入；息屏 10 分钟后服务仍在；切换 Wi-Fi 后 IP 与二维码刷新。

浏览器矩阵：Chrome、Edge、Safari（iOS 设备访问手机服务），确认 Kotlin 的 `Range` 与 MIME 行为与 Go 无差。

## 7. 编号与提交约定

- 提交信息格式：`<type>(android): [A2-3] 一句话`；无任务 ID 的提交视为纯文档或格式化。
- 一个任务一条可回滚提交；**同一 commit 内同时更新 `STATUS.md`** 的状态看板，必要时追加进度日志。
- 打 tag 前，该 Phase 在 `STATUS.md` 中必须全部为 `done` 或显式 `dropped`。
- Windows 下提交含中文信息时，先把消息写成 UTF-8 临时文件再 `git commit -F`，避免 PowerShell 代码页导致乱码；临时文件用完删除。
- `AGENTS.md` 建议 cherry-pick 回 `go-pc`：其中「webui 是唯一共享资产」这条约束对 PC 侧同样成立。

## 8. 风险与长期成本（必须知情）

- 工作量约为「Go 编进 APK」方案的 **4–6 倍**，Phase 2 占 60%。
- 最高风险三项：zip 字节级 parity、multipart 流式解析、WebSocket 协议细节 —— 故全部前置到 Phase 0。
- 长期税：协议每次演进要改两次。建议制度化为「PC 侧改动必须同时更新 `contract/` fixtures，安卓 CI 不过就不发版」。
- 自写 HTTP 层的安全面由本项目承担：头部解析、路径穿越防护、`Range` 边界、multipart 边界都要自己守住，Go `net/http` 白捡的东西一个都不能省。
- 附带收益：无 NDK 与 CGO，构建链只有一套。但 F-Droid 仍会因 `MANAGE_EXTERNAL_STORAGE` 拒绝收录，这与语言无关。

## 9. 提交顺序（本次落地计划）

1. `docs(android): [A-DOC] 落地执行计划与状态看板` —— 新建 `android` 分支，只提交 `AGENTS.md`、`docs/android/PLAN.md`、`docs/android/STATUS.md`（任务全部 `pending`），不含任何代码。
2. `chore(android): [A0-1..A0-3] 新建 Gradle 骨架与 zip/HTTP/WS 探针` —— Phase 0 + Phase 1 目录骨架，不含业务逻辑。
3. 此后按 §5 任务编号表推进。
