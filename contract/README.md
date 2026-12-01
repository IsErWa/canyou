# contract/ —— PC 与安卓的跨语言契约夹具

这里是 **PC（Go）侧的事实标准**：每个用例集一份输入 `cases.txt` 与一份期望输出 `oracle.txt`，
安卓侧（Kotlin 探针）必须原样复现 oracle。目录与文件全部由脚本生成，**不要手改**。

## 生成与校验

```powershell
# 重录（只在 PC 行为有意变更时执行，改动要同一次提交入库）
powershell -ExecutionPolicy Bypass -File scripts\record-contract.ps1

# 校验：先查漂移，再跑双端对拍
powershell -ExecutionPolicy Bypass -File scripts\check-contract.ps1
```

`check-contract.ps1` 有两段，任意一段失败即退出码非 0：

1. **漂移守卫** —— 用 `record-contract.ps1` 重录到临时目录，与入库的 `contract/` 逐文件比字节。
   PC 侧改了行为却没重录，这里就会失败。这就是 PLAN §8 那条制度化约束的执行体：
   「PC 侧改动必须同时更新 `contract/` fixtures，安卓 CI 不过就不发版」。
2. **双端对拍** —— 跑全部 `scripts\check-*.ps1`（Go 现算 vs Kotlin），再把 Kotlin 产物与这里的
   `oracle.txt` 逐行比一次，证明「安卓认的就是契约这一份」。

## 用例集

| 目录 | 录制来源 | 覆盖 |
| --- | --- | --- |
| `list/` | `tools/probe/golist` | `/api/list` 的 24 例请求 + JSON 转义 |
| `zipdl/` | `tools/probe/gozipdl` | `/api/zip` 30 例（store 字节级、deflate 结构级、下载记录） |
| `upload/` | `tools/probe/goupload` | `/api/upload` 26 例（重名、非法名、multipart 边界） |
| `downloads/` | `tools/probe/godownloads` | 下载记录的 start/finish/append/保留条数与 HTTP 接口 |
| `gate/` | `tools/probe/gogate` | 门禁 wrap 的导航与接口语义、设备快照 |
| `chat/` | `tools/probe/gochat` | WebSocket 握手、事件序列、批量与保留策略 |
| `config/` | `tools/probe/goconfig` | 配置读写、限速归一、`Save` 的 JSON 字节形状 |
| `webui/` | `tools/probe/gowebui` | `files.html` / `gate.html` 的报告 + 26 份 HTML 原始产物 |
| `zip/` | `tools/probe/gozip` | zip 条目清单（参考产物 1.2 MB 不入库，摘要记在 `manifest.json`） |

`manifest.json` 记录每个文件的字节数与 SHA-256、参考 zip 的摘要，以及录制的 Go 版本与基线提交；
它本身不参与字节比对（里面的时间与提交号会随录制变化）。

## 不在这里的用例

- **netinfo**：oracle 含本机真实网卡名与地址，换台机器必然不同（见 `STATUS.md` K-46）。
  它只留在 `scripts\check-netinfo.ps1` 的双端对拍里。
- **sql**：没有 Go 侧 oracle。对拍对象是真 SQLite（`tools/probe/pysql/sqlcheck.py` 复放 Kotlin
  录下的语句），由 `scripts\check-sql.ps1` 负责。
- **server / app**：服务生命周期与安卓外壳探针，没有可录的跨语言输入输出对，
  由 `scripts\check-server.ps1` 与 `scripts\check-app.ps1` 自己做端到端断言。

## 权威性

本目录是**事实标准**。两边冲突时以它为准，并立刻确认是哪一侧偏离：
PC 行为有意变更 → 重录并同提交入库；PC 行为无意变更 → 那是回归，先修 PC。
