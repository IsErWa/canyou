# AGENTS.md

本仓库并行开发两个客户端，共享程度不同。接手任何任务前先读完本页。

## 分支现状

| 分支 | 角色 | 内核 |
| --- | --- | --- |
| `go-pc` | Windows 桌面版，主线（已发布 `v2.0.0-go-pc`） | Go：`internal/**` + `internal/desktop`（winc） |
| `android` | 安卓版，开发中 | 纯 Kotlin 自写 HTTP 服务，**不含 Go 代码** |

标签命名：`v<x.y.z>-go-pc`、`v<x.y.z>-android`。

## 硬约束

1. Android 提交不得进入 `go-pc`；PC 侧修复用 `cherry-pick` 单向同步到 `android`。
2. `internal/webui/{templates,styles,scripts}` 是两端唯一共享资产（Gradle 构建期同步进 APK assets）。改它必须同步更新 `contract/` fixtures，否则两端行为悄悄分叉。
3. PC 侧 `go test ./...`、`go vet ./...`、`tests/integration` 必须全程全绿；抽取 fixtures 不得改动 PC 业务代码路径。
4. 截图与文档匿名化：不得出现真实 IP、主机名、Windows 账户目录、共享绝对路径、访问密码、真实文件名。
5. 动手前先读 `docs/android/STATUS.md` 的「当前焦点」；收工前必须更新状态看板与进度日志。

## 文档索引

- `docs/android/PLAN.md` —— 安卓版执行计划与任务编号表（权威版本，方案改动只改这里）
- `docs/android/STATUS.md` —— 执行状态、已确认决策、已知坑、进度日志
- `docs/android/DIFFERENCES.md` —— PC 与安卓的平台差异清单（哪些差异允许、哪些算 bug）
- `docs/android/DEVICE-CHECKLIST.md` —— 真机验收的可执行清单（A4-4/A6-3）：逐条操作/判据/取证命令 + 截图归档规范；§11 另记 Android 模拟器（AVD `canyou34`，`android-34` x86_64）已跑通的子集。真机专属条目在没有手机时仍记 `blocked`；`A6-3` 的 6 张截图已在 `docs/images/android-*.png`。
- `contract/` —— PC 与安卓的跨语言契约夹具（Go 侧事实标准）：`scripts\record-contract.ps1` 重录，`scripts\check-contract.ps1` 查漂移 + 双端对拍。**改 PC 行为必须同提交重录**
- `tools/probe/` —— Phase 0 探针（纯 JVM + 本地 Go，**不依赖 Android SDK**）：`run.ps1` 一条命令跑完 A0-1/A0-2/A0-3；`java/` 是被测的自写最小实现，`gohttp/`、`gozip/`、`wsclient/` 是用 Go 标准库与 gorilla 做参照的对端
- `README.md` / `README.en.md` —— 面向用户

## 接手协议（新 Agent 冷启动 5 步）

1. 读本页。
2. 读 `docs/android/STATUS.md` 的「当前焦点」与「已知坑」。
3. `git log --oneline -15`。
4. 跑现有验证：**一条命令** `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-all.ps1`（依次跑 `check-pc` → `check-contract` → `check-version` → `check-kotlin` → `check-android` → `tools\probe\run.ps1`，末行应为 `== 全部离线验证通过`；`-SkipContract`/`-SkipAndroid`/`-SkipProbe` 可跳过长项）。单独跑时的含义：PC 侧 `go build ./...`；Phase 0 探针 `tools\probe\run.ps1`（无需 Android SDK）；安卓侧 `scripts\check-kotlin.ps1`（用 IntelliJ 自带的 kotlinc 全量编译 `android/` 源码，无需 Gradle/SDK），以及 `scripts\check-zip.ps1`（A2-5 zip 字节级回归）、`scripts\check-list.ps1`（A2-6 `/api/list` 与 Go oracle 逐行对拍）、`scripts\check-zipdl.ps1`（A2-7 `/zip` 与 Go oracle 逐行对拍，含下载记录）、`scripts\check-upload.ps1`（A2-8 `/upload` 与 Go oracle 逐行对拍，含落盘目录清单）、`scripts\check-downloads.ps1`（A2-9 下载记账与 `/api/downloads` 与 Go oracle 逐行对拍）、`scripts\check-sql.ps1`（A2-10 建库/迁移：Kotlin 内存模型与本机 Python 自带的真 SQLite 双引擎快照逐行对拍）、`scripts\check-gate.ps1`（A2-11/A2-12 门禁 `gate.Wrap`+`/gate/*` 与设备规则，与 Go oracle 逐行对拍）、`scripts\check-chat.ps1`（A2-13 `/ws/chat` 房间事件与握手，与 Go oracle 逐行对拍：真监听 + 手写帧客户端）、`scripts\check-config.ps1`（A2-14 配置读写与 Go 逐行对拍）、`scripts\check-netinfo.ps1`（A2-15 局域网地址探测：`PreferredIPIndex` 逐行对拍 + 安卓命名的合成网卡自检）、`scripts\check-webui.ps1`（A2-16 两个页面壳与 Go 渲染结果逐行 + 逐字节对拍）、`scripts\check-android.ps1`（A1-1/A1-2/A5-1 真 Gradle 构建 + APK 内前端资产逐字节比对；缺 JDK17/SDK 时打印 SKIP 且 exit 0，加 `-Release` 连 release 一起验）。`check-kotlin.ps1` 与 `check-android.ps1` 不可互相替代：Kotlin 替身拦不住「Java 重载签名收窄」类错误（STATUS.md K-54）。
5. 把要做的任务在 `STATUS.md` 里置为 `in-progress`，再开始改代码。

## 一条命令跑完全部验证

```powershell
powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1       # 全部离线验证（下面五项 + Phase 0 探针）
```

拆开跑（排查时用）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\check-contract.ps1   # 契约漂移 + 双端对拍 + 4 个回归脚本
powershell -ExecutionPolicy Bypass -File scripts\check-pc.ps1         # go build/vet/test + PC 代码零改动守卫
powershell -ExecutionPolicy Bypass -File scripts\check-version.ps1    # 版本归一与 PC 同规则
powershell -ExecutionPolicy Bypass -File scripts\check-kotlin.ps1     # 全量编译 android/（需 kotlinc）
powershell -ExecutionPolicy Bypass -File scripts\check-android.ps1 -Release  # 真 Gradle 构建 + APK 资产比对（需 JDK17 + Android SDK；缺则 SKIP）
```
