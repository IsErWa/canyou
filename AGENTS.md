# AGENTS.md
本仓库并行开发两个客户端（`go-pc` 桌面版 / `android` 手机版）。接手任何任务前先读完本页；细节都在 `docs/android/`。标签沿用 `v<x.y.z>-go-pc` / `v<x.y.z>-android`。

## 分支现状

| 分支 | 角色 | 内核 |
| --- | --- | --- |
| `go-pc` | Windows 桌面版，主线（已发布 `v2.0.0-go-pc`） | Go：`internal/**` + `internal/desktop`（winc） |
| `android` | 安卓版 | 纯 Kotlin 自写 HTTP 服务，**不含 Go 代码** |

## 硬约束

1. Android 提交不得进入 `go-pc`；PC 侧修复用 `cherry-pick` 单向同步到 `android`。
2. `internal/webui/{templates,styles,scripts}` 是两端**唯一共享资产**（构建期同步进 APK assets）；改它必须同步更新 `contract/` fixtures，否则两端行为悄悄分叉。
3. PC 侧 `go test ./...`、`go vet ./...`、`tests/integration` 必须全程全绿；抽取 fixtures 不得改动 PC 业务代码路径。
4. 截图与文档匿名化：不得出现真实 IP、主机名、账户目录、共享绝对路径、访问密码、真实文件名。
5. 动手前先读 `docs/android/STATUS.md` 的「当前焦点」；收工前必须更新状态看板与进度日志。

## 文档索引

- `docs/android/`：`PLAN.md`（执行计划与任务编号表，**权威版本**，方案改动只改这里）、`STATUS.md`（状态看板 / 已确认决策 / 已知坑 `K-n` / 进度日志）、`DIFFERENCES.md`（平台差异清单，哪些允许哪些算 bug）、`DEVICE-CHECKLIST.md`（真机验收清单，§11 记模拟器已覆盖的子集）。
- `contract/`（跨语言契约夹具，Go 侧事实标准；`scripts\record-contract.ps1` 重录、`scripts\check-contract.ps1` 校验）、`tools/probe/`（Phase 0 探针，纯 JVM，不依赖 Android SDK）、`README.md` / `README.en.md`（面向用户）。

## 接手协议（冷启动 5 步）

1. 读本页。
2. 读 `STATUS.md` 的「当前焦点」与「已知坑」。
3. `git log --oneline -15`。
4. 跑 `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-all.ps1`（6 步：`check-pc` → `check-contract` → `check-version` → `check-kotlin` → `check-android` → `tools\probe\run.ps1`，末行应为 `== 全部离线验证通过`；各步含义与可跳过项见 `STATUS.md`「当前焦点」）。
5. 把要做的任务在 `STATUS.md` 里置为 `in-progress`，再开始改代码。
