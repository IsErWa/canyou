# Android 执行状态

> 权威任务定义见 [`PLAN.md`](./PLAN.md) §5；接手流程见仓库根 `AGENTS.md`。
> 本文件小标题的顺序与名称**不可改**，便于后续 Agent 与脚本定位。
> 状态取值只允许：`pending` / `in-progress` / `blocked` / `done` / `dropped`。

## 当前焦点

- 进行中：无。下一步 `A0-1`（zip store 精确长度探针）。
- 卡点：本机无 Android SDK、无 Gradle、无 kotlinc（实测见 K-8）。`A1-1` 及之后依赖 `assembleDebug` 的任务无法验证；`A0-*` 三项可用 JDK 17 的 `javac`/`java` 以纯 JVM 方式先跑。
- 待用户决定：① Phase 0 路线（纯 JVM harness / 先装 Android SDK+Gradle / 盲写骨架）；② `AGENTS.md` 是否 cherry-pick 回 `go-pc`（见 K-6）。

分支：`android`（从 `go-pc` HEAD `bcb9279` 切出）。基线提交：见「进度日志」最新一条。

## 状态看板

### Phase 0 技术探针

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A0-1 | zip store 精确长度探针 | pending | — | 与 Go 产物除时间戳外逐字节 diff 为空；`Content-Length` 与实际字节相等 | — |
| A0-2 | 自写 HTTP 层边界探针 | pending | — | Range/206/If-Range/HEAD/keep-alive/chunked/multipart 跨 buffer 全过 | — |
| A0-3 | RFC6455 服务端探针 | pending | — | 与现有 `chat.js` 真实连通，含掩码/分片/ping-pong/关闭码 | — |
| A0-4 | 探针结论归档 | pending | — | 三项均 `done` 或写明退路 | — |

### Phase 1 工程骨架

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A1-1 | Gradle/AGP 工程与目录骨架 | pending | — | `./gradlew assembleDebug` 通过 | — |
| A1-2 | webui 资产同步任务 | pending | — | 产物内 assets 与 `internal/webui` 源一致 | — |
| A1-3 | 源码分层包结构 | pending | — | 六包无循环依赖 | — |
| A1-4 | ZXing core 二维码依赖 | pending | — | 未引入 AndroidX Camera artifact | — |

### Phase 2 服务端移植

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A2-1 | `HttpServer`/`HttpRequest`/`HttpResponse` | pending | — | A0-2 用例回归 | — |
| A2-2 | `MultipartStream` | pending | — | 与 Go 解析结果字段级一致 | — |
| A2-3 | `RangeSpec` 与静态文件服务 | pending | — | `ETag`/`Last-Modified`/`Accept-Ranges` 与 Go 对齐 | — |
| A2-4 | `TokenBucket` 双层限速 | pending | — | 与 Go `bandwidth` 同用例对照 | — |
| A2-5 | `ZipStreamWriter` | pending | — | A0-1 扩展到 store/deflate 双模式 | — |
| A2-6 | `ListApi` | pending | — | `/api/list` JSON 与 fixtures 一致 | — |
| A2-7 | `ZipApi` + 下载记录接入 | pending | — | `/zip` 字节级 parity + 记录落库 | — |
| A2-8 | `UploadApi` | pending | — | 2 GB 上限、改名递增、无残留 | — |
| A2-9 | `DownloadsApi` + `DownloadRecorder` | pending | — | 三类型三态、合并窗口、保留条数 | — |
| A2-10 | SQLite 打开与迁移 | pending | — | schema 与旧 Go `sqlite.go` 一致；版本拦截生效 | — |
| A2-11 | `GateApi` | pending | — | 403/500 语义、`check` 不新增、`theme` 不补建 | — |
| A2-12 | `DeviceRules` | pending | — | 名称/did/头像色/`WithIPTail` 用例 | — |
| A2-13 | `ChatRoom` + WS 集成 | pending | — | 事件序列与 fixtures 一致 | — |
| A2-14 | `AppConfig` | pending | — | 默认值与非法值归一对齐 PC | — |
| A2-15 | `NetInfo` | pending | — | 接口优先级与排除表生效 | — |
| A2-16 | `IndexRenderer` | pending | — | 产出 HTML 与 Go 渲染结果 diff 为空 | — |

### Phase 3 安卓外壳

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A3-1 | `ShareService` 前台服务 | pending | — | 息屏 10 分钟服务仍在 | — |
| A3-2 | 权限流程 | pending | — | API 29/33/34 分档实测 | — |
| A3-3 | `MainActivity` 控制面板 | pending | — | 字段与 PC 逐项对照 | — |
| A3-4 | `WorkspaceActivity` WebView 桥接 | pending | — | PLAN §6.4 八条逐验 | — |
| A3-5 | App 自身免密登记 | pending | — | 设密码后 App 内不卡门禁页 | — |
| A3-6 | SAF 树 URI → 真实路径 | pending | — | 常见目录映射正确 | — |

### Phase 4 一致性验收

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A4-1 | 录制 `contract/` fixtures | pending | — | 未改动 PC 业务代码路径 | — |
| A4-2 | 双端 diff 回归 | pending | — | 响应体/响应头/zip 字节无差异 | — |
| A4-3 | 浏览器矩阵 | pending | — | Chrome/Edge/Safari 行为一致 | — |
| A4-4 | 真机手测清单 | pending | — | PLAN §6.5 全表，记录机型与系统版本 | — |
| A4-5 | PC 侧回归守卫 | pending | — | `go test ./...`、`go vet ./...`、`tests/integration` 全绿 | — |

### Phase 5 构建与发布

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A5-1 | `assembleRelease` 与版本注入 | pending | — | 单 APK 通吃全 ABI；版本号归一 | — |
| A5-2 | `.github/workflows/android.yml` | pending | — | tag `v*-android` 触发成功出包 | — |
| A5-3 | keystore 与签名 | pending | — | keystore 不在库内 | — |

### Phase 6 文档

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A6-1 | 两个 README 同步 | pending | — | 中英条目一一对应 | — |
| A6-2 | 平台差异清单 | pending | — | 差异项均有说明 | — |
| A6-3 | 安卓截图 | pending | — | 通过匿名化检查（K-5） | — |

## 已确认决策

| 决策 | 选择 | 依据 | 可重开条件 |
| --- | --- | --- | --- |
| 服务栈语言 | 纯 Kotlin，不打包 Go | 用户明确要求；避免 NDK/CGO 双工具链 | Phase 0 三项探针中任一被判定不可行 |
| HTTP 层 | 自写最小实现，不用 Ktor/NanoHTTPD | 体积与语义完全可控 | 自写实现无法守住安全边界（头部解析、穿越防护） |
| 行为保真度 | 全量对齐 PC，含 store 精确 `Content-Length` | 用户选择 | 验收阶段发现无法字节级 parity |
| 存储 | Android 内置 SQLite，照旧 `sqlite.go` 移植 | bbolt 无 JVM 绑定；旧实现是现成规格 | 出现必须保留 bbolt 数据兼容的需求 |
| 前端 | 复用 `internal/webui/{templates,styles,scripts}` | 「页面功能样式一致」的硬约束 | 无 —— 这是不可谈判项 |
| 文件权限 | `MANAGE_EXTERNAL_STORAGE` | `share` 层全部建立在真实 POSIX 路径假设上 | 决定上 Google Play 时须改方案 |
| 分发 | 侧载 + 国内商店，不上 Play | 上一条的直接后果 | 同权限选型 |
| 分支 | `android`，标签 `v<x>-android` | 与 `v2.0.0-go-pc` 命名对齐 | — |
| 执行文档 | 落在仓库 `docs/android/` + 根 `AGENTS.md` | 跨 AI 工具交接 | — |

## 已知坑

编号 `K-<n>`，四元组：症状 / 根因 / 处理 / 影响面。

- **K-1 前端样式脚本是内联注入的**
  症状：若安卓侧改用 `<link>`/`<script src>` 引静态资源，主题切换与首屏样式与 PC 不一致。
  根因：`internal/webui/render.go` 把 CSS/JS 白名单内容直接嵌进 HTML，不产出资源引用。
  处理：`IndexRenderer` 必须复刻内联注入与白名单顺序，`theme-bootstrap.js` 排在最前。
  影响面：`webui/render.go`、`webui/embed.go` → `api/IndexRenderer`（A2-16）。

- **K-2 WebView 不开 DOM Storage 会串设备身份**
  症状：每次刷新都出现新设备，聊天未读与下载记录错乱。
  根因：`identity.js` 把设备指纹 `did` 存 localStorage，WebView 默认关闭 DOM Storage。
  处理：`setDomStorageEnabled(true)`，并在 A3-5 预置 `did`。
  影响面：`app/WorkspaceActivity`（A3-4、A3-5）。

- **K-3 store 模式长度依赖 Go 私有帧常量**
  症状：直接照搬 PC 的 `Content-Length` 公式到 Java，zip 长度对不上、浏览器百分比失真。
  根因：PC 版按 Go `archive/zip` 的帧结构推算（局部头 30、数据描述符 16、中央目录 46、结束记录 22、扩展时间戳 9）；`java.util.zip` 帧结构不同。
  处理：以 A0-1 探针实测为准重新推导，不信任公式。
  影响面：`share/zip.go` → `zip/ZipStreamWriter`（A0-1、A2-5）。

- **K-4 旧 SQLite 实现已被删除，只存在于历史**
  症状：在当前分支找不到 `storage/sqlite.go`，误以为要照 bbolt 设计移植。
  根因：提交 `9b79629` 把存储层从 SQLite 迁到 bbolt 并删了 `sqlite.go`。
  处理：`git show 9b79629^:internal/storage/sqlite.go` 取回作为移植规格。
  影响面：`store/`（A2-10）。

- **K-5 截图与文档匿名化**
  症状：文档截图泄露真实 IP、主机名、Windows 账户目录、共享绝对路径、访问密码、真实文件名。
  根因：直接拿真实环境截图。
  处理：沿用 `bcb9279` 固化的约束，只用隔离演示数据（该提交在两个 README 中已写明）。
  影响面：A6-3、两个 README。

- **K-6 `AGENTS.md` 目前只在 `android` 分支**
  症状：PC 侧的 Agent 读不到「webui 是唯一共享资产」这条约束。
  根因：本次计划仅在 `android` 分支提交文档。
  处理：待用户决定是否 cherry-pick 回 `go-pc`。
  影响面：仓库根 `AGENTS.md`。

- **K-7 PowerShell 下 git 中文提交信息乱码**
  症状：提交信息在 `git log` 显示为乱码，或终端回显异常。
  根因：PowerShell 代码页与参数传递对 UTF-8 不友好。
  处理：提交信息写成 UTF-8 临时文件后 `git commit -F <file>`，用完删除；终端回显乱码不代表存储层乱码，需落文件核验。
  影响面：本仓库全部提交操作。

- **K-8 本机工具链实测（2026-11-30）**
  症状：`gradle`、`kotlin` 命令不存在；`ANDROID_HOME`/`ANDROID_SDK_ROOT` 均为空；`%LOCALAPPDATA%\Android`、`%ProgramFiles%\Android`、`C:\Android` 均不存在；PATH 上的 `java` 是 **corretto 11.0.16**。
  根因：未安装 Android Studio / Android SDK / Gradle；`~/.jdks` 下有多个 JDK 但默认版本偏低。
  处理：AGP 8.x 需 JDK 17 —— 已确认可用 `~\.jdks\corretto-17.0.10`（另有 `graalvm-jdk-17.0.12`、`order_jdk-17.0.14`、`corretto-21.0.12.1`），构建前显式设 `$env:JAVA_HOME`，不要依赖 PATH。A1+ 必须先装 Android SDK + Gradle；纯 JVM 探针无需 Android SDK。
  影响面：`A1-1`（无法验证）、`A5-*`、CI 镜像选型。

- **K-9 zip deflate 模式不能要求字节级 parity**
  症状：按「除时间戳外逐字节 diff 为空」验收 deflate 模式，会在不同运行时而失败。
  根因：deflate 输出取决于 zlib 构建版本，Desktop JVM 与 Android libcore 不保证一致；store 模式不压缩、CRC32 由规范固定，因此字节可对齐。
  处理：验收分两档 —— store 要求逐字节 diff 为空且 `Content-Length` 严格相等；deflate 只要求 zip 结构合法、条目与内容一致。两端浏览器侧只需「能解压 + 进度可用」。
  影响面：`A0-1`、`A2-5`、`A4-2` 的验收口径。

## 进度日志

追加式，倒序。格式：`日期 | 任务 ID | 做了什么 | 验证命令与结果 | 遗留`。

- **2026-11-30 | A-DOC | 从 `go-pc`（`bcb9279`）新建 `android` 分支，落地 `AGENTS.md`、`docs/android/PLAN.md`、`docs/android/STATUS.md`；同时实测本机工具链** | 落地前 `git status --short` 为空；`.gitignore` 未忽略 `docs/`；`go build ./...` 退出码 0（PC 代码零改动）；`git log -1 --format=%B` 落文件核验为无 BOM 的 UTF-8 | 需装 Android SDK 与 Gradle（K-8）才能进 A1-1；Phase 0 路线待用户定（当前焦点 ①）；K-6 待用户定；下一步 A0-1。

## 接手协议

1. 读仓库根 `AGENTS.md`（分支、硬约束）。
2. 读本文件「当前焦点」与「已知坑」。
3. `git log --oneline -15`，确认在 `android` 分支。
4. 跑现有验证：PC 侧 `go build ./...`；安卓侧 `./gradlew test`（骨架未建时可跳过）。
5. 把要做的任务置为 `in-progress` 再动手；收工前更新状态看板、必要时追加进度日志，同一 commit 提交代码与状态。
