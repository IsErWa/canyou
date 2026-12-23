# Android 执行状态

> 权威任务定义见 [`PLAN.md`](./PLAN.md) §5；接手流程见仓库根 `AGENTS.md`。
> 本文件小标题的顺序与名称**不可改**，便于后续 Agent 与脚本定位。
> 状态取值只允许：`pending` / `in-progress` / `blocked` / `done` / `dropped`。

## 当前焦点

- 2026-12-06：`A3-3` 主页目录入口卡片背景 `done`。复用现有白色 16dp 圆角卡片，不改间距、自适应规则或目录跳转；`check-android` / `check-kotlin` / `check-app` EXIT=0（Gradle 13s，APK 6.61 MB，共享资产 20/0 差异）。已连同上一轮图标更新保留数据安装到 S23，设备 APK SHA-256 与本机一致；真机目检卡片、点击进入设置、主页滑动位置不变及三页完整控件/无滚动检查通过，配置 SHA-256 不变，当前进程未见致命异常。系统应用信息页确认桌面同源彩色图标，活动常驻通知引用新静态资源，结束回主页且原运行服务保持运行；匿名化截图留本地。归档截图 `docs/images/android-panel-light.png` 已在 AVD 重拍（目录行显示白卡，地址为虚拟 `10.0.2.16:8080`，目录值脱敏为 `Shared folder`），`DIFFERENCES` §5 外观行同步。本轮未重测多尺寸矩阵或文件传输。

- 2026-12-05：`A3-3` 应用/常驻通知图标统一已实现。复用桌面实际使用的 `internal/assets/favicon-128x128.ico`（128px），补 Android 自适应应用图标；共享服务改为同源静态单色图形，不改真实下载进度通知或服务逻辑。`check-kotlin` / `check-app` / `check-android` EXIT=0，APK 6.61 MB、资产 20/0 差异；AVD 安装后在系统应用信息页确认原图，在通知栏确认单色图形，活动通知引用新资源，交互检查未改配置。当时 S23 无线 ADB 离线，图标版未安装到真机；2026-12-06 已随目录卡片背景更新安装并补验，见上条。

- 2026-12-05：`A3-3` 地址同行与三页无滚动适配 `done`，覆盖此前滚动布局。主页完整 `http://IP:端口` 同行；三页按窗口宽高调整留白、二维码和分栏，短屏隐藏装饰标题/辅助说明，键盘 `adjustResize`。AVD 实测 320×568dp、568×320dp、800×1280dp 与 360×780dp/1.3 倍字号，三页均无滚动，输入框和主按钮完整可见且至少 48dp；小屏实际滑动前后控件位置不变。S23 已保留数据覆盖安装最终 APK（设备/本机 APK SHA-256 一致），三页滑动和两页键盘通过，未见当前进程致命异常。`check-kotlin` / `check-app` / `check-android` EXIT=0，APK 6.61 MB、共享资产 20/0 差异。结束时 ZIP 选择为 `deflate`，与此前配置指纹仅差这一项，来源未确定，未覆盖当前选择；其他配置保持一致。模拟器显示参数已恢复，归档截图已更新；未宣称覆盖所有极小分屏、任意字号或真机横屏。

- 2026-12-05：`A3-3`「连接中心」已原生实现并通过无线 ADB 保留数据覆盖安装到 Galaxy S23（Android 16）。主页拆分服务状态/纵向扫码/目录入口，设置按目录与连接分组，限速为两组双列字段和打包单选行，保存紧随表单；固定浅色 `#F7F8FB`、强调蓝 `#285BDB`、68dp 三页导航，标题随内容滚动。`check-pc`、`check-kotlin`、`check-app`、`check-android` 均 EXIT=0（Gradle `BUILD SUCCESSFUL`，APK 6.60 MB，资产 20/0 差异）；契约检查调用被用户取消，本轮未重跑。S23 三页/目录快捷入口/蓝色输入手柄/键盘下滚动到保存通过，配置文件安装前后 SHA-256 一致，未见当前进程 `AndroidRuntime` 崩溃；结束回到主页未运行态。AVD 验证启停、打包切换与保存，并重拍归档截图；最终视觉仍待用户验收，本轮未测横屏/大字号/传输。
- 2026-12-05：`A3-3` 控制面板视觉定稿（「连接票据」扁平风，在底部三页签结构上整体重做视觉）：灰白底 `#F4F5F7`、零阴影零渐变；主页只有一张白色发丝边票据卡——左侧二维码、右侧等宽 IP 与端口、`复制地址`/`浏览器打开` 双按钮、发丝分隔线、卡内实心主按钮（运行中墨色「停止服务」/未运行强调蓝「启动服务」）；设置页为单张列表卡（32dp 灰色图标圆 + 内嵌浅灰输入框），限速页为表头/输入表格 + 下划线打包模式页签 + 置底保存按钮；底部导航为 60dp 平底白条 + 顶部发丝线，仅图标/文字着色表示激活。`themes.xml` 面板窗口/状态栏/导航栏统一 `#F4F5F7`，IP 选择弹窗换蓝强调色 `Theme.Canyou.Dialog`。纯代码实现，未加 material-components/Compose，字段不变、PC 同字文案不变；`check-kotlin` 通过、`check-app` 134 项 EXIT=0、`check-android` `BUILD SUCCESSFUL`（APK 6.58 MB，资产 20/0 差异）；AVD `canyou35` 验证三页签、运行/空闲启停、IP 切换 `10.0.2.16↔10.0.2.15`、打包模式切换、保存与重启保持；归档截图 `docs/images/android-panel-light.png` 已按新面板重拍；随后通过无线 ADB 在 Galaxy S23 / Android 16 / 1080×2340 / 480dpi 保留数据覆盖安装，三页切换与数字键盘布局复验通过，保存按钮未被键盘遮挡，当前进程日志未见 `AndroidRuntime` 崩溃。真机视觉仍有待优化点：主页/设置页下方留白偏多，输入光标保留系统默认绿色；未改配置值，结束时返回主页未运行态。
- 进行中：**Phase 4/5/6 收口** —— `A4-1`/`A4-2`/`A4-5`、`A5-1`/`A5-2`/`A5-3`、`A6-1`/`A6-2` 已落地；`A4-3` 取得 Chrome 158 与 Edge 158（同为 Chromium 内核）真实浏览器证据；`A6-3` 已用 Android 模拟器拍齐 6 张图并归档 [`docs/images/android-*.png`](../images/)（`done`）；`A4-4` 已按 [`DEVICE-CHECKLIST.md`](./DEVICE-CHECKLIST.md) 在模拟器上跑通可覆盖子集（含息屏 10 分钟、划卡、`kill -9` 自恢复、上传选择器、打包下载落盘、系统深浅色切换、未读角标与 PDF/文本外链，见该文件 §11；打包下载、深色、外链分别暴露出 K-63、K-65、K-69 并已修）；2026-12-03 新增 AVD `canyou35`（Android 15 / API 35）补上 K-71 的设备侧验证（视口 `innerH=754` dp 恰为屏高减去状态栏+导航栏、`safe-area-inset-top=0`、深度色与浅色表现同 API 34，见 §11），真机专属条目仍记 `blocked`。2026-12-04 首次真机补测（Galaxy S23 / Android 16 / API 36，`targetSdk 35`，见清单 §12）：K-71 开关在 Android 16 上仍生效（`innerH=738`、inset 0）；6.1/6.2/6.3 换网、2.7 大文件 413、7.1 厂商权限弹窗、7.8 深浅色、8.2 Chrome 目录页通过；1.4 在 One UI 8 上划卡=强制停止（K-74），1.5 息屏进入 Doze 后网络不可达（K-75），均为厂商/系统电源行为；换网后旧地址不刷新是应用缺陷，已修（K-73）。`A4-4` 仍 `blocked`，只剩 iOS Safari（8.1）、双机聊天（3.1/3.2）与 `targetSdk 36` 的 inset 布局；2026-12-04 晚补测 7.5 Custom Tab、8.3 Samsung Internet、2.8 外部浏览器上传均通过（清单 §12）。
- 契约已制度化：`contract/` 是 Go 侧事实标准（9 个用例集、43 个文件 + `manifest.json`；参考 zip 1 286 808 字节只记 sha256，不入库）。`scripts\record-contract.ps1` 重录，`scripts\check-contract.ps1` 两段校验（重录漂移守卫 + 8 个契约对拍 + 4 个回归脚本），末行 `== 契约回归通过 ==`。**改 PC 行为必须同提交重录**（PLAN §8）。
- 一条命令跑完：`powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1`（6 步：`check-pc` → `check-contract` → `check-version` → `check-kotlin` → `check-android` → `tools\probe\run.ps1`，末行 `== 全部离线验证通过 ==`；`-SkipContract`/`-SkipAndroid`/`-SkipProbe` 可跳过长项）。单项含义：`check-pc.ps1`（`go build`/`vet`/`test` + `git diff go-pc -- internal cmd tests go.mod go.sum` 必须为空，并先清掉三个浏览器验收开关）、`check-contract.ps1`（契约漂移 + 双端对拍）、`check-version.ps1`（版本归一 11 个样本）、`check-kotlin.ps1`（全量编译，无需 SDK）、`check-android.ps1`（真 Gradle 构建 + APK 内资产逐字节比对，缺 JDK17/SDK 时打印 SKIP 并 exit 0）。
- 浏览器矩阵（A4-3）：`CANYOU_GATE_PREVIEW=1` 起 18082 预览、headless Chromium 起 19222 CDP，`CANYOU_UI_BROWSER=1 go test ./tests/integration -run TestResponsiveBrowser` → Edge `PASS (52.67s)`、Chrome `PASS (52.29s)`，截图落在 `dist/screenshots`。Safari 需 iOS 设备，未覆盖（A4-4 一并记录）。
- 工具链现状（K-8 / K-53 / K-71 更新）：**已可完整构建** —— JDK 17（`~/.jdks/corretto-17.0.10`）+ Android SDK（`%LOCALAPPDATA%\Android\Sdk`，`platforms;android-35`（compileSdk 用）+ `platforms;android-34`（AVD `canyou34` 用，保留）+ `build-tools;34.0.0`）+ Gradle 8.7（wrapper 三件套入库，`android/gradlew` 在 Git 索引里是 `100755`）。`assembleDebug`/`assembleRelease` 均已实测通过（A1-1/A5-1）；`compileSdk`/`targetSdk` 已对齐 Spec 的 35（minSdk 29），APK 实测 `compileSdkVersion='35' targetSdkVersion='35'`。
- 换机复现：`scripts\check-android.ps1` 自己找 JDK17 与 SDK；本机直连 `repo.maven.apache.org` 只有百来 KB/s 且会断流（K-53），先设 `CANYOU_MAVEN_MIRROR=https://maven.aliyun.com/repository/public`、`CANYOU_GOOGLE_MIRROR=https://maven.aliyun.com/repository/google` 再跑——**`-Release` 也必须带**：`lintVitalAnalyzeRelease` 要拉 `com.android.tools.lint:lint-gradle`，直连 `dl.google.com` 会 TLS 握手失败（K-53 实测 2m6s 失败）。
- 运行环境（`A4-4`/`A6-3` 实测口径）：AVD `canyou34`（`pixel_5` / AOSP `android-34` default **x86_64** / emulator 37.3.10 / WHPX / `-no-window -gpu swiftshader_indirect`），设备侧地址 `10.0.2.16` 是 AOSP 虚拟 NAT 段（不是真实局域网地址），主机侧用 `adb forward tcp:18080 tcp:8080` 访问。2026-12-03 追加 AVD `canyou35`（同配置，AOSP `android-35` default x86_64，首次启动 userdata 约 7.4 GB），专门补 K-71 的设备侧验证；其图像同样走 `adb forward tcp:18080 tcp:8080`。截图与日志均按这个环境脱敏；模拟器能证明「应用逻辑 + 平台接线」，不能代替真机的休眠、厂商电源管理、真实网卡与系统授权弹窗。2026-12-04 起追加真机口径：Samsung Galaxy S23（Android 16 / API 36，1080×2340 dpr 3.0，`targetSdk 35` debug APK），Wi-Fi 与热点地址分别按 `192.0.2.x` / `198.51.100.x` 脱敏。
- 剩余卡点：`A4-4` 在 2026-12-04 真机补测后只剩 iOS Safari（8.1）、双机聊天（3.1/3.2）与 `targetSdk 36` 的 `WindowInsets` 布局（7.5/8.3/2.8 已于 12-04 晚补测通过）；1.4 划卡被三星强制停止（K-74）与 1.5 息屏 Doze（K-75）已定性为厂商/系统电源行为，是否需要产品内缓解（电池优化白名单引导等）待定。`A5-2`（`android.yml`）从未触发过，需推 `v*-android` tag 并配好 4 个 secrets 才能证明出包。
- 待用户决定：`AGENTS.md` 是否 cherry-pick 回 `go-pc`（见 K-6）。

分支：`android`（从 `go-pc` HEAD `bcb9279` 切出）。基线提交：见「进度日志」最新一条。

## 状态看板

### Phase 0 技术探针

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A0-1 | zip store 精确长度探针 | done | `2a82069` | `tools/probe/run.ps1`：8 条目 store zip 为 1286808 字节，与 Go 产物逐字节一致（286 个字段 0 差异、8 条 CRC 一致）；补零分支长度不变；deflate 只验可解压（K-9） | 2026-12-01 |
| A0-2 | 自写 HTTP 层边界探针 | done | `2a82069` | `tools/probe/run.ps1`：`报文比对: 54/54`，Range/206/If-Range/If-None-Match/HEAD/keep-alive/chunked/multipart 跨 buffer 全过；multipart 8 种切分位置一致 | 2026-12-01 |
| A0-3 | RFC6455 服务端探针 | done | `2a82069` | `tools/probe/run.ps1`：`WS 比对: 102 项通过 / 0 项不一致`，与 gorilla/websocket v1.5.3 双向互通 + 13 种握手变体 + 16 例非法帧矩阵 | 2026-12-01 |
| A0-4 | 探针结论归档 | done | `2a82069` | 三项均 `done`，坑位已落 K-10..K-23，「进度日志」含复跑命令与原始数字 | 2026-12-01 |

### Phase 1 工程骨架

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A1-1 | Gradle/AGP 工程与目录骨架 | done | `3ba05a1` / 本轮 | wrapper 三件套入库（`android/gradlew` 8692B、`gradlew.bat` 2918B、`gradle-wrapper.jar` 43453B，`gradlew` 在 Git 索引里是 `100755`），`gradle-wrapper.properties` 仍是仓库自带的 `gradle-8.7-bin`；`minSdk 29` / `compileSdk 35` / `targetSdk 35`（K-71）；`scripts\check-android.ps1` 实跑 `./gradlew assembleDebug` → `BUILD SUCCESSFUL`（AGP 8.5.2 仅告警「未测到 35」），产物 `app-debug.apk` 6.3 MB（在 PLAN §2 预估的 6–10 MB 区间），`aapt dump badging` → `compileSdkVersion='35' targetSdkVersion='35'`、`sdkVersion:'29'` | 2026-12-02 |
| A1-2 | webui 资产同步任务 | done | `3ba05a1` / 本轮 | `assets.srcDir(syncWebuiAssets)` 把同步任务挂成资产目录的 builtBy；`scripts\check-android.ps1` 解压 `app-debug.apk` 后按**相对路径**（`templates/**`、`styles/**`、`scripts/**` 共 19 个 + `favicon.ico`）与 `internal/webui`、`internal/assets` 逐个 SHA-256 比对 → `前端资产比对：20 个，不一致 0 个`；源目录零改动 | 2026-12-01 |
| A1-3 | 源码分层包结构 | done | `3ba05a1` | 六包 `app/api/net/ws/zip/store` 无循环依赖：`scripts\check-kotlin.ps1` 把全部源码 + 探针替身一次性编译通过（`Kotlin 编译检查通过`，exit=0），`./gradlew assembleDebug` 再用真 SDK 编译一遍同样 exit=0 | 2026-12-01 |
| A1-4 | ZXing core 二维码依赖 | done | `3ba05a1` | `android/gradle/libs.versions.toml` 与 `app/build.gradle.kts` 的依赖清单只有 `androidx.core:core-ktx`、`androidx.browser:browser`、`com.google.zxing:core:3.5.3`、`junit`；无任何 CameraX / `androidx.camera` artifact。`assembleDebug` 已实跑，四条依赖全部解析成功 | 2026-12-01 |

### Phase 2 服务端移植

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A2-1 | `HttpServer`/`HttpRequest`/`HttpResponse` | done | `faaadc7` | `scripts/check-kotlin.ps1` 编译通过（kotlinc 2.0.21，`-language-version 1.9`，JVM 17）；语义仍待 A0-2 报文夹具回归（需先能起服务）；K-13 已改取第一个查询值 | 2026-12-01 |
| A2-2 | `MultipartStream` | done | `a44ca4f` | 编译通过；边扫边界边落盘（超 32 MiB 转临时文件）、preamble 1 MiB 上限、解析失败清理临时文件；字段口径照 `share/upload.go` | 2026-12-01 |
| A2-3 | `RangeSpec` 与静态文件服务 | done | `26ede84` | 编译通过（本轮修掉 `checkIfMatch`/`checkIfNoneMatch` 的 `String?` 推断错误）；判定顺序、416/304/206、多区间 boundary 60 hex 照 `ProbeServer.java`（K-14） | 2026-12-01 |
| A2-4 | `TokenBucket` 双层限速 | done | `a959a6b` | 编译通过；容量 `min(64 KiB, rate/10)`、单块 32 KiB、generation 防热更新补额度、5 分钟空闲清扫，全部照 `internal/bandwidth/limiter.go` | 2026-12-01 |
| A2-5 | `ZipStreamWriter` | done | `8614291` | `scripts/check-zip.ps1`：`store 产物与 Go 逐字节一致`（1286808 字节、长度预估相等）、补零分支同长、deflate 8/8 条回读一致 | 2026-12-01 |
| A2-6 | `ListApi` | done | `2008d57` | `scripts/check-list.ps1`：24 例请求 + 7 例 JSON 转义，`对拍通过：134 行完全一致`；覆盖 200/404/400/405、穿越收敛、`null`/空体/重复键/尾随垃圾、`items` 为 `null` 的错误形态、CJK/emoji/`&`/U+2028 及银行家舍入 | 2026-12-01 |
| A2-7 | `ZipApi` + 下载记录接入 | done | `679b8e5` | `scripts/check-zipdl.ps1`：30 例请求（单文件/单目录/多目标/逗号分隔/base 子目录/空目录/字节序/根混合/缺失/越界/等于 base/父级/`..` 收敛/非法转义/`;` 分隔/GET/无 did/非法 did/deflate×2 等），`对拍通过：290 行完全一致`；store 用例 `body-sha256` 与 Go 逐字节相同且 `Content-Length` 相等，deflate 只比条目结构（K-9/K-29）；下载记录 kind/name/count/total/status/files 逐字段对齐（Go 侧读的是 bbolt 落库结果） | 2026-12-01 |
| A2-8 | `UploadApi` | done | `a24484e` | `scripts/check-upload.ps1`：26 例请求（405 / 未配置 / 声明 2 GB+1 / 非 multipart / 无 boundary / 截断 / 无 file 分片 / 单文件 / 落盘重名 / 双文件 / 同请求重名 / 非法名 ×4 / 路径穿越 / Windows 路径 / 点文件 / 尾点 / 双扩展 / `filename*` / 空文件 / CJK / emoji 序 / 5 文件），`对拍通过：208 行完全一致`（响应头 + JSON 实体 + 落盘目录清单）；另跑 Kotlin 自检 `[selfcheck] 解析中途越限：413 + Connection: close，无残留`（K-12；Go 侧需真灌 2 GB 才走得到） | 2026-12-01 |
| A2-9 | `DownloadsApi` + `DownloadRecorder` | done | `5547799` | `scripts/check-downloads.ps1`：`对拍通过：328 行完全一致`；覆盖三类（`file`/`zip`/`preview`）三态（`running`/`done`/`aborted`）、preview 5 分钟合并窗口（含恰好 5 分钟与 5 分 1 秒）、保留条数 0–100000 与越界报错、`recentPreview` 只向前扫 8 条、`DeleteDownloads` 跳过 running、`MarkStaleRunning` 跨设备改写、`X-Device-ID`/`?did=` 取值与非法回落、`/api/downloads` 的 405/400/500/200 与键序（`active`<`ok`<`records`<`retention`）；单次拉取固定 `limit=0`（等价 Go 的 `LoadDownloads(did, 0)`，即 200 条叠加 500 上限，请求体的 `limit` 字段两边都不使用） | 2026-12-01 |
| A2-10 | SQLite 打开与迁移 | done | `f9fe0d1` | `scripts/check-sql.ps1`：`对拍通过：74 行完全一致`、`82 次查询与录制结果一致`；8 个场景（全新库 / 旧版 `did` 主键门禁表迁移 / 中间态补 `color`+`theme` / `user_version=2` 拒绝且不改库 / `settings.retention=0` 报错且不裁剪 / 5 条聊天裁剪成最新 2 条 / 二次打开幂等 / 下载记录与 `MemoryDownloadDb` 逐条一致）；终态快照逐列比对 `pragma_table_info` 的 name/type/notnull/default/pk 与 `WITHOUT ROWID` | 2026-12-01 |
| A2-11 | `GateApi` | done | 81ed2bb | `scripts/check-gate.ps1`：`对拍通过：348 行完全一致`；覆盖 `check` 不新增、`theme` 不补建、密码错 403、未授权导航出密码页而接口 403、`did` 取值顺序（header → 多个 `?did=` 从后往前 → `?id=`）、`favicon.ico` 直通、`Cache-Control: no-store`、非法 JSON/顶层 `null`、键序 `allowed`<`did`<`id`<`name`<`ok`<`theme`、`requiresPassword` 随密码开关 | 2026-12-01 |
| A2-12 | `DeviceRules` | done | 81ed2bb | 同一脚本的规则步骤：名称 1–32 rune/控制字符/合法 UTF-8、`did` 8–64 位小写十六进制、`sanitizeName` 去控制字符与 32 字截断、`stripIPTails`+`WithIPTail`（含 IPv6 不加尾段、非 ASCII 数字）、`PeerIP`、8 种头像色 | 2026-12-01 |
| A2-13 | `ChatRoom` + WS 集成 | done | a446416 | `scripts/check-chat.ps1`：`对拍通过：346 行完全一致`（真 `chat.Manager` + `httptest` 真监听 + 手写帧客户端 vs `ChatManager` + `HttpServer` + 独立手写帧客户端）；覆盖未开启 403、8 种握手拒绝、welcome/history/ready/presence、message/坏 JSON/大小写键/全空白、rename/color 与写回门禁、hide/delete/read/visible/retention、requestId 过长/201 条 ids/未知 type/顶层数组、随机 id 连接、关闭回声与 left 广播、重连权威名、未掩码帧 1002、超 16 KiB 帧 1009、disable 后 403 | 2026-12-01 |
| A2-14 | `AppConfig` | done | ed60990 | `scripts/check-config.ps1`：`对拍通过：140 行完全一致`；覆盖默认端口 8080、`zip_mode` 归一（含空串 / `Deflate` / `garbage`）、四项限速默认 10 MB/s 与 0 不限、密码明文 + SHA-256 hex 并存、`Save` 的 `MarshalIndent` 字节形状、`json.Unmarshal` 的 `checkValid` 先行（语法错零赋值 / 类型错部分赋值 / 顶层 `null` / 重复键后值赢 / 大小写不敏感键）；文件缺失时提前返回（K-47） | 2026-12-01 |
| A2-15 | `NetInfo` | done | c44eaf0 | `scripts/check-netinfo.ps1`：`对拍通过：24 行完全一致`（`PreferredIPIndex`：原选择优先、失效回 0、空回 -1）+ `selfcheck ok: 8 项`（安卓命名的排除表 `dummy/ifb/tun/p2p/rmnet`、`wlan/ap/swlan/rndis` 优先级、链路本地与非法地址丢弃、同 rank 内按 IP 字节序、空扫描、当前网络优先、PC 形网卡序）；真实网卡扫描无法跨语言逐行比（K-46） | 2026-12-01 |
| A2-16 | `IndexRenderer` | done | e05fbab | `scripts/check-webui.ps1`：`对拍通过：52 行完全一致、26 个 HTML 逐字节相同`；9 例 `files.html`（四种开关组合、空版本回 `dev`、`<b>&"'`+=</b>`、CJK/emoji、空 IP、IPv6 尾段）与 17 例 `gate.html`（站内路径 / `//evil.com` / `http://` / 相对路径 / 引号 / 反引号 / 尖括号 / 空格 / 反斜杠 / 换行 / CJK 带 `&`），先逐行比 `len` + `sha256`、再逐文件比字节；两套转义语义见 K-48 | 2026-12-01 |

### Phase 3 安卓外壳

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A3-1 | `ShareService` 前台服务 | done | `035b7fc` / `156b0fb` | `check-server.ps1` 46 项冒烟 + `check-app.ps1`：`ShareServer` 按 Go 顺序装配并真起端口，`ServerController` 启停/重启/配置落盘全绿；`ShareService` 为 `specialUse` 前台服务（`stopWithTask=false`、`START_STICKY`、通知每 3 秒刷新地址与在途数）。息屏 10 分钟与划卡存活属真机项（A4-4） | 2026-12-01 |
| A3-2 | 权限流程 | done | `035b7fc` / `156b0fb` / 本轮 | `check-app.ps1`：`Permissions.plan` 29/30/33/34 四档与 `storageReady` 断言通过；清单接线逐项核对（MANAGE_EXTERNAL_STORAGE、POST_NOTIFICATIONS、FOREGROUND_SERVICE_SPECIAL_USE、usesCleartextTraffic）；通知被拒有可读提示（`onRequestPermissionsResult` → `toast(Texts.MSG_NOTIFY_OFF)`，K-66）。系统授权弹窗的实机表现见 A4-4 的 7.1 | 2026-12-02 |
| A3-3 | `MainActivity` 控制面板 | done | `035b7fc` / `156b0fb` / 本轮未提交 | 原生 Views「连接中心」，共用字段/PC 文案不变，无新增依赖；应用与常驻通知已换桌面同源图标（AVD/S23 验证），主页目录入口补白色 16dp 圆角卡片；主页完整地址同行，三页无滚动，按实际窗口高度压缩留白/二维码并在横向宽屏分栏，68dp 底部导航、蓝色输入强调色。此前 `check-kotlin` / `check-app` / `check-pc` 通过，本轮 `check-android` EXIT=0；此前 AVD 320×568 / 568×320 / 800×1280dp 与 360×780dp/1.3 倍字号三页通过，输入/主按钮完整 48dp。S23 当前 APK 校验一致，卡片目检/目录跳转/主页滑动/三页控件通过，配置 SHA-256 不变，未见崩溃；此前设置/限速键盘通过，保留当前 `deflate`。卡片真机匿名化截图留本地，最终视觉仍待用户验收；未覆盖任意极小窗口/字号、真机横屏或本轮文件传输 | 2026-12-06 |
| A3-4 | `WorkspaceActivity` WebView 桥接 | done | `035b7fc` / `156b0fb` | 八条桥接的判定逻辑有断言：`PreviewRouting`（第 5 条，kindOf 与 `files.js` 同序、PDF 交浏览器/媒体留 WebView、只认本机）、`DownloadNaming`（第 4 条，RFC 5987/引号/URL 回退/路径净化）、`PostDownload`（第 4 条补：打包下载 `POST /zip` 的接管口径、注入脚本只拦 `/zip`、重名 `(N)` 递增，K-63）、did 注入与返回键脚本落点静态核对；第 2 条（不强制深色）靠 `WorkspaceActivity` 的窗口主题 `Theme.Canyou.Workspace`（`DayNight`）让页面自己的「跟随系统」拿到真实值（K-65）；第 5 条补 `a.blank` 点击注入（K-69：`target="_blank"` 在 WebView 默认配置下被丢弃，改由 `BrowserLinks` 转 `CustomTabsIntent`）；其余为平台调用，真机项见 A4-4 | 2026-12-02 |
| A3-5 | App 自身免密登记 | done | `035b7fc` / `156b0fb` | `check-app.ps1`：设密码后未授权出密码页 → `SelfEnroll.unlock` 成功 → 门禁名单写入（名以 `Android` 开头）→ 带 `X-Device-ID` 直达目录页；密码错误不登记；请求体形状与转义断言通过 | 2026-12-01 |
| A3-6 | SAF 树 URI → 真实路径 | done | `035b7fc` / `156b0fb` | `check-app.ps1` 12 例：primary/SD 卡/卷根/中文/`document` 形态正确，`..`/绝对路径/坏转义/`home` 卷/无冒号/其它 provider 全部拒绝 | 2026-12-01 |

### Phase 4 一致性验收

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A4-1 | 录制 `contract/` fixtures | done | `01e2669` | `scripts\record-contract.ps1`：9 个用例集（list/zipdl/upload/downloads/gate/chat/config/webui/zip）→ `contract/<case>/{cases,oracle}.txt` + 26 份 HTML + `manifest.json`，共 43 个文件；PC 业务代码零改动（`git diff go-pc` 为空）。重录两次逐字节一致（`漂移检查通过：43 个文件逐字节一致，参考 zip 摘要一致`） | 2026-12-01 |
| A4-2 | 双端 diff 回归 | done | `01e2669` | `scripts\check-contract.ps1 -ParityOnly` → `== 契约回归通过 ==`：8 个契约对拍逐个 `Kotlin 与契约一致`（list 134 / zipdl 290 / upload 208 / downloads 328 / gate 348 / chat 346 / config 140 / webui 52 行 + 26 HTML），4 个回归脚本 `通过`（zip/sql/server/app）。差异归一化口径见 K-31（权限位）、K-34（OS 错误文本）、K-37（时间戳） | 2026-12-01 |
| A4-3 | 浏览器矩阵 | done | `ae075d7` | headless Chromium 19222 + 门禁预览 18082：Edge 158 `--- PASS: TestResponsiveBrowser (52.67s)`、Chrome 158 `--- PASS: TestResponsiveBrowser (52.29s)`；覆盖 1440×900/1100×800/1024×768/768×1024/390×844/360×640/844×390、深浅色、面板平级导航、上传反馈、媒体释放、断线重连，截图落 `dist/screenshots`。Safari/iOS 无设备，随 A4-4 未覆盖 | 2026-12-01 |
| A4-4 | 真机手测清单 | blocked | `9204cc1` / 本轮 | 可执行清单：[`DEVICE-CHECKLIST.md`](./DEVICE-CHECKLIST.md)（10 节 60+ 条）。**模拟器实测已覆盖的条目**（AVD `canyou34`，Android 14 / API 34 / x86_64）：1.1 前台通知（`isForeground=true types=40000000`）、1.2 浏览器开目录页（`GET /` 200 / 132823 B）、1.3 Home 后仍可访问、1.4 划卡后 pid 不变仍可访问（`stopWithTask=false`）、1.5 息屏 10 分钟内下载成功且服务未被回收、1.6 `kill -9` 后 `START_STICKY` 拉起新进程、停止→启动后配置与授权不丢（K-57）、2.2 store zip 下载记录（`kind=zip count=2 total=372`）、3.1 双端互发消息（`message id=1`）、4.1/4.3 下载与预览记录（同一文件 5 分钟内只记 1 条）、4.2/4.8 记录落 SQLite 且刷新仍在、5.1/5.2 未授权 did 与错误密码均被拦（403 / 34 B 且不新增设备记录）、5.3 密码解锁后设备入册、5.4/5.6 WebView 直进工作区与清空密码后不拦、7.2 面板字段、7.4/2.8 上传（SAF 选上传目录 → `onShowFileChooser` 选文件 → 「上传成功」且落盘 `示例文件(1).txt`）、7.5 新标签页预览（点 PDF/文本一次即外部打开，K-69）、7.6 单文件 `DownloadManager` 与打包下载原生落盘（K-63）、7.7 返回键先关面板、7.8 深色跟随（系统 `night` 下 `data-theme=dark`，K-65）、7.9 did 刷新后不变、7.10 软键盘不遮挡、7.1 系统授权弹窗（回收 `POST_NOTIFICATIONS` 后重开面板→系统弹窗点「DON'T ALLOW」→toast「通知未授权…」，K-66；`appops set … MANAGE_EXTERNAL_STORAGE deny` 后点「启动服务」→toast「需要「所有文件访问」权限…」+ 跳系统 `All files access → Canyou (dev)`；`pm grant`/`appops allow` 恢复后 `isForeground=true`、通知回、`GET /` 200）、2.1 大目录（600 项，冷态 1 810 ms / 热态 749 ms）、2.3 deflate 打包（`chunked` 无长度、可解压）、2.4/2.5 限速（单连接 0.96 MB/s；两连接共享同一份单客户端额度；设 0 后 11.5 MB/s）、3.2 删除/隐藏双端语义、4.4 中断记 `aborted`（K-67）、4.5 进行中不可删、4.6 保留条数=2、4.7 清空含 `running`、3.3 未读角标（另一台 did 发消息后两处 `[data-unread]` 由 `hidden` 变 `4`、逐条 +1，点「消息」后归 0 且服务端水位线 `lastRead=8`，CDP 取证见 K-68）、6.1 Wi-Fi 关闭/恢复后服务存活（AVD IP 不变，换网段仍需真机）；明细与命令见该文件 §11。**API 35 补充实测**（AVD `canyou35`，Android 15 / API 35，2026-12-03）：1.1 前台服务（`isForeground=true foregroundId=1 types=0x40000000`、通知渠道 `canyou.share`）、1.2 `GET /` `200 / 132 821 B` chunked no-store 且内联资产完整、2.1 `/api/list`、单文件下载 `200 / 12 B`、zip store `200`（中文名 176 B 可解压）、7.8 深色 `data-theme=dark`/`rgb(16, 20, 29)` 与浅色 `rgb(244, 246, 250)`；**K-71 设备侧验证**：CDP 读到 `innerH=754` dp = `2340/2.75=851.6` − 状态栏 49.5 − 导航栏 48，`env(safe-area-inset-top)=0`，`windowOptOutEdgeToEdgeEnforcement=true` 生效、面板标题不被系统栏遮住；注意 API 35 上直接 `am start` 非导出的 `WorkspaceActivity` 会被拒（`Permission Denial … not exported`），需走面板「浏览器打开」。**真机补测**（Galaxy S23 / Android 16 / API 36，`targetSdk 35`，2026-12-04，明细见清单 §12）：1.1/1.2 前台服务与目录页 `200 / 132 827 B`、1.3 Home 后仍可访问、1.6 重进 App 自动恢复（`pid=6512`）；1.4 **不通过**——One UI 8 划卡触发强制停止（`reason=10 subreason=21`、`due to MARs #2`，K-74）；1.5 **不通过**——息屏后 `mWakefulness=Dozing`，进程与前台服务仍在但主机/loopback/USB forward 全部不可达（K-75）；2.7 上传 2 GiB+1 字节回 `413` + `Connection: close`；6.1 关 Wi-Fi → 「未找到局域网IP」、恢复 → 回原地址、开热点 → 3 s 内切到热点地址（修复前停在旧地址，K-73）；6.2 仅移动数据提示无局域网地址；6.3 主机接热点后 `200 / 132 827 B`；7.1 三星通知权限弹窗 + `MANAGE_EXTERNAL_STORAGE` 生效，SAF 不能选 `Download` 根目录、需选子目录；7.8 深浅色 `rgb(16, 20, 29)` / `rgb(244, 246, 250)`；K-71 在 Android 16 上 `innerH=738`、inset 0，开关仍生效；8.2 Chrome 可打开目录页（下载/预览/视频拖动未逐项走）；7.5 真机点 txt 拉起 Chrome `CustomTabActivity`、8.3 Samsung Internet 过隐私同意后目录页正常、2.8 Chrome 系统选择器选 3.2 MB JPG 上传成功（`Download/CanyouUpload/…jpg`，3 360 551 B）。**仍 blocked**：8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` 后的真正 `WindowInsets` 布局 | 2026-12-04 |
| A4-5 | PC 侧回归守卫 | done | `83e5717` | `scripts\check-pc.ps1`：`go build ./...`、`go vet ./...`、`go test ./... -count=1` 全绿（脚本先清掉 `CANYOU_GATE_PREVIEW`/`CANYOU_BANDWIDTH_PREVIEW`/`CANYOU_UI_BROWSER`，残留值会让 `TestGateBrowserPreview` 真起服务、撞 `go test` 10 分钟超时），且 `git diff go-pc -- internal cmd tests go.mod go.sum` 为空（抽取 fixtures 没碰 PC 业务路径） | 2026-12-01 |

### Phase 5 构建与发布

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A5-1 | `assembleRelease` 与版本注入 | done | `4ee4483` / 本轮 | 版本归一已对拍：`scripts\check-version.ps1` → `版本对拍通过：11 个样本`（label↔`versionName`、`VERFILE`↔`releaseVersion`、`versionCode` 单调 `1000001 < 1000002 < 1001000 < 2000000`），非法样本两端一致拒绝，`versioninfo.json` sha256 不变。`app/build.gradle.kts` 从 `version.properties` 注入 versionName/versionCode、`minSdk 29` + 无 ABI 过滤（单 APK）。**`assembleRelease` 已实测**：CI 原样重放（`VER=v1.0.1-android` → 去后缀 → `android_version.ps1` → `versionName=1.0.1.0 versionCode=1000001 releaseVersion=v1.0.1`）→ `./gradlew assembleRelease` → `aapt2 dump badging` 读到 `versionCode='1000001' versionName='1.0.1.0'`，产物 `app-release-unsigned.apk` 5.25 MB，按 `Canyou-android-v1.0.1.apk` 拷进 `dist/`。同时修掉真实缺陷：`syncWebuiAssets` 只挂 destinationDir 时 `generateReleaseLintVitalReportModel` 没有依赖声明（改为 `assets.srcDir(syncWebuiAssets)`）。升级到 compileSdk/targetSdk 35 后在 HEAD 上复跑 `check-android.ps1 -Release`（带 `CANYOU_*_MIRROR`）→ `BUILD SUCCESSFUL in 1m 31s`、`app-release-unsigned.apk` 5.26 MB、前端资产 20/20 一致；`aapt2 dump badging` → `compileSdkVersion='35' targetSdkVersion='35'`、`sdkVersion:'29'`；`aapt2 dump resources -v` → `Theme.Canyou`/`Theme.Canyou.Workspace` 的 `()` 与 `(night)` 都带 `0x0101069a=true`（`windowOptOutEdgeToEdgeEnforcement`）。又在 HEAD 上按 `android.yml` 原样重放一次（`VER=v1.0.1-android` → 去后缀 → `android_version.ps1` → `versionName=1.0.1.0 versionCode=1000001 releaseVersion=v1.0.1`）→ `./gradlew :app:assembleRelease` → `BUILD SUCCESSFUL in 1m 3s`，`aapt2 dump badging` 读到 `versionCode='1000001' versionName='1.0.1.0' compileSdkVersion='35' targetSdkVersion='35'`、`sdkVersion:'29'`，产物 `dist/Canyou-android-v1.0.1.apk` 5 515 075 字节（`android/version.properties` 用后即删，`git status` 仍干净） | 2026-12-02 |
| A5-2 | `.github/workflows/android.yml` | in-progress | `4ee4483` / 本轮 | 工作流已落地：tag `v*-android` + `workflow_dispatch`；`contract` job 先跑 `check-pc.ps1` + `check-contract.ps1` 才允许构建；`build-release` 用 JDK 17 + `gradle/actions/setup-gradle`（只做缓存，版本以 wrapper 为准，不再固定 `gradle-version`）+ `./gradlew :app:assembleRelease`，`apksigner verify --print-certs` 后改名 `dist/Canyou-android-<releaseVersion>.apk` 再上传 release。本地已把每一步命令原样跑通，但**工作流本身从未触发过**：需推 tag 加 4 个 secrets 才能证明出包（K-50 记录了与 PC `release.yml` 的 `v*` 重叠） | 2026-12-01 |
| A5-3 | keystore 与签名 | done | `4ee4483` / 本轮 | 只认 `CANYOU_KEYSTORE`/`CANYOU_KEYSTORE_PASSWORD`/`CANYOU_KEY_ALIAS`/`CANYOU_KEY_PASSWORD` 四者齐全才注册 release `signingConfig`（缺一即退回未签名构建，不静默用调试签名）；实测：临时 PKCS12 keystore + 四个环境变量 → 产物从 `app-release-unsigned.apk` 变为 `app-release.apk`（5 507 291 字节），`build-tools\34.0.0\apksigner.bat verify --print-certs` 输出 `Signer #1 certificate DN: CN=SignCheck, OU=CI, O=Canyou, L=NA, ST=NA, C=CN`、exit=0；keystore 与 `version.properties` 均已从工作树删除；`android/.gitignore` 忽略 `*.keystore`/`keystore/`/`version.properties`，`git status` 确认库内无密钥材料 | 2026-12-01 |

### Phase 6 文档

| ID | 任务 | 状态 | 提交 | 验证方式 | 最后更新 |
| --- | --- | --- | --- | --- | --- |
| A6-1 | 两个 README 同步 | done | `ae075d7` | `README.md` / `README.en.md` 同步新增「安卓客户端 / Android App」小节（独立 Kotlin 内核、一份前端、前台服务、权限、构建命令、tag `v*-android`、产物名、四个签名变量），系统要求、技术栈、项目结构三处一一对应 | 2026-12-01 |
| A6-2 | 平台差异清单 | done | `ae075d7` | `docs/android/DIFFERENCES.md` 7 节（内核与依赖、存储路径、权限与后台、浏览器行为、控制面板、构建发布、明确不允许的差异）；逐条标注「允许的差异」与「算 bug」，含 K-32（`\` 分隔符）、K-34（OS 错误文本）、K-46（网卡名） | 2026-12-01 |
| A6-3 | 安卓截图 | done | 本轮 | 6 张图已归档并逐张脱敏：`android-panel-light.png`（控制面板主页：运行中 8080 / 10.0.2.16 / 二维码 / 底部「主页·设置·限速」三页签；2026-12-05 视觉重做后按新 UI 重拍）、`android-files.png`（工作区目录页 390×844 竖屏）、`android-chat.png`（公共聊天室双端消息）、`android-downloads.png`（下载记录 1 条 zip 完成）、`android-gate.png`（未授权浏览器门禁页）、`android-notification.png`（常驻通知）。来源为 AVD `canyou34`（Android 14 x86_64；`android-panel-light.png` 于 2026-12-05 用 `canyou35` 按新面板重拍），地址是 AOSP 虚拟 NAT `10.0.2.16`、目录是模拟器公开下载目录、文件名是示例文件，满足 `AGENTS.md` 硬约束 4。原生面板主题固定 `Theme.Material.Light.NoActionBar`，不产出深色面板；WebUI 深浅色由 A4-3 的浏览器矩阵截图覆盖（§9 已同步该口径）。门禁页截图显示 `Canyou 共享 · dev`：未盖版本的调试构建与 PC `cmd/canyou/main.go` 的 `var Version = "dev"` 同字（`app/build.gradle.kts` 缺 `version.properties` 时回退 `dev`） | 2026-12-01 |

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
  补充（2026-12-01）：`~/.gradle/wrapper/dists` 里只有 `gradle-7.1-bin`、`gradle-7.5.1-bin` 两个**未完成下载**（只有 `.part` 文件，没有真正的发行版），因此仍无可用 Gradle；`android/gradle/wrapper/gradle-wrapper.jar` 也是同样原因缺席，需装好 Gradle 后跑一次 `gradle wrapper` 生成。
  补充（2026-12-01，二次实测）：**kotlinc 其实存在** —— `C:\Program Files\JetBrains\IntelliJ IDEA 2024.3.5\plugins\Kotlin\kotlinc\bin\kotlinc.bat`（kotlinc-jvm 2.0.21，可直接跑）。`scripts/check-kotlin.ps1` 用它做全量编译检查（`-jvm-target 17 -language-version 1.9`），并额外喂入 `tools/probe/kotlin-stub/BuildConfig.kt` 顶替 AGP 生成的类；`scripts/check-zip.ps1` 在此之上跑 A2-5 的 zip 字节级回归。**「已写未编译」不再是常态**，但 Gradle/AGP/SDK 仍缺，APK 构建与 Android API 可用性仍需真工具链。

- **K-9 zip deflate 模式不能要求字节级 parity**
  症状：按「除时间戳外逐字节 diff 为空」验收 deflate 模式，会在不同运行时而失败。
  根因：deflate 输出取决于 zlib 构建版本，Desktop JVM 与 Android libcore 不保证一致；store 模式不压缩、CRC32 由规范固定，因此字节可对齐。
  处理：验收分两档 —— store 要求逐字节 diff 为空且 `Content-Length` 严格相等；deflate 只要求 zip 结构合法、条目与内容一致。两端浏览器侧只需「能解压 + 进度可用」。
  影响面：`A0-1`、`A2-5`、`A4-2` 的验收口径。

- **K-10 `ZipInputStream` 拒绝 STORED + 数据描述符**
  症状：用 `java.util.zip.ZipInputStream` 回读 A0-1 的 store 产物，抛 `only DEFLATED entries can have EXT descriptor`。
  根因：Go `archive/zip` 对每个条目都置通用标志位 0x8（数据描述符），JDK 流式读取器不接受 STORED 配 EXT，但浏览器、Windows 资源管理器、7-Zip 均正常。
  处理：安卓侧回读 zip 只能用 `ZipFile`（有随机访问）或自解中央目录；不要用 `ZipInputStream` 验证产物。测试套件里也不要把 `ZipInputStream` 当断言工具。
  影响面：`A0-1`、`A2-5`、`A2-7`。

- **K-11 zip 长度必须预估算出，不能写完再量**
  症状：想用「先写到临时文件再取大小」来充当 `Content-Length`，遇到 GB 级目录时磁盘与时间都撑不住，进度条也没法按字节推进。
  根因：PC 版是流式直写并把 `Content-Length` 事先算好（局部头 30/中央目录 46/结束记录 22，按条目名与大小累加）。
  处理：照 A0-1 已验证的帧布局自算（8 条目 → 1286808 字节、286 个字段 0 差异、补零分支长度不变），写出口径固定为「先算后写」。
  影响面：`A2-5`、`A2-7`。

- **K-12 2 GB 上传上限只能模拟验证**
  症状：按「真灌 2 GB」验收 A2-8，单机跑一次就要几分钟且吃满磁盘。
  根因：上限判定发生在 `Content-Length` 与 multipart 计数两处，与数据本身无关。
  处理：探针用「声明超过上限的 `Content-Length`」+ 「分片计数溢出」两组用例覆盖，走同一代码路径而不实际灌满 2 GB（见 `tools/probe/gohttp/main.go` 注释）。
  影响面：`A2-8`、`A0-2`。

- **K-13 同名查询参数只能取第一个**
  症状：`?a=1&a=2` 在两端取到不同的值。
  根因：Go 的 `r.URL.Query().Get(k)` 返回 `vs[0]`（第一个），而 `tools/probe/java/HttpLite.java` 的 `queryParam` 取最后一个。
  处理：`A2-1` 在正式实现里改成取第一个，并把这条当成「照 PC 对齐」的硬口径；探针夹具不覆盖同名多值，因此它不会被自动化发现。
  影响面：`A2-1`、`A2-11`（`/api/gate?check` 等）。

- **K-14 multipart boundary 是 60 个十六进制字符**
  症状：自算出 multipart 响应的 `Content-Length` 与 Go 差一位。
  根因：Go `mime/multipart` 的 `randomBoundary` 生成 30 个随机字节后按 `%x` 格式化，得到 **60** 个小写十六进制字符（`writer.go:85`），不是「30 个字母数字」。
  处理：`A2-3` 的多区间 206 响应按 60 字符 boundary 算长度；比对时把 boundary 字面值归一化再比字节。
  影响面：`A2-3`、`A4-2`。

- **K-15 响应头顺序不是契约**
  症状：直接逐字节 diff 两端响应，报出一批「只差头顺序」的假失败。
  根因：两侧都用 map 装响应头，遍历顺序与实现细节挂钩；`Content-Length`/`Date`/`Connection` 还由各自的框架层插入。
  处理：比对前先按「状态行 + 头排序 + 实体」归一化（`WsProbe.Resp.toString` 就是这套），真正的契约只有头的集合与实体字节。
  影响面：`A0-2`、`A0-3`、`A4-2`。

- **K-16 小实体必须写 `Content-Length`，不能默认分块**
  症状：拒绝握手/错误页在自写实现里是 `Transfer-Encoding: chunked`，Go 是 `Content-Length`，两端报文对不上。
  根因：`net/http` 对 `http.Error` 这类小实体直接声称长度，写完立即结束；自写 HTTP 层默认「长度未知就分块」。
  处理：凡是复刻 `http.Error` 的响应，都显式写 `Content-Length`（`WsProbe.plainBody`/`ProbeServer.error`），再交给统一的提交逻辑。
  影响面：`A0-2`、`A0-3`、`A2-1`。

- **K-17 ServeMux 用未解码路径判非规范**
  症状：`/files/../secret.txt` 会得到 307，而 `/files/%2e%2e/secret.txt` 直接 404，两端若判据不同就会一边跳转一边不跳。
  根因：Go 的 `ServeMux` 拿 `r.URL.EscapedPath()`（未解码的 request-target）做 `cleanPath` 比对，而 `StripPrefix`/`FileServer` 作用在解码后的 `URL.Path` 上。
  处理：路由层用原始 path 判 `clean` 并 307，取文件时用 `decodedPath()` 再 `path.Clean`，编码过的 `..` 只能落到「文件不存在」。
  影响面：`A2-1`、`A2-3`（`tools/probe/java/ProbeServer.java` 已按此实现并验证）。

- **K-18 PC 版会把服务端绝对路径写进 HTTP 响应**
  症状：上传失败时响应里带着服务端的绝对路径。
  根因：PC 版把 `os` 层错误原样拼进消息（`HttpProbe` 第 540 行附近注释）。
  处理：安卓侧同样照发以保 parity，但根路径必须是 App 的私有目录；**不要**把它当可改的「体验优化」，否则 A4-2 的字节级比对会失败。要不要在两端一起改，属于产品决定。
  影响面：`A2-8`、`A4-2`、`A6-2`。

- **K-19 处理器提前断连必须发 RST**
  症状：客户端拿不到刚写出的响应，报 `Connection reset`。
  根因：处理器不读尽请求体就结束，内核接收缓冲里还有未读数据，`close` 会回 RST 并把已发出的数据一起丢掉。
  处理：自写 HTTP 层在「提前结束」路径上显式 `setSoLinger(true, 0)`（`HttpLite.Response.abortAfter`），与 `net/http` 的观感一致；探针里上传超限、非法方法等用例都断言两端同为 reset。
  影响面：`A0-2`、`A2-1`、`A2-8`。

- **K-20 RFC6455 的判定细节必须照抄 gorilla**
  症状：安卓侧客户端在某种异常帧上被 PC 断开，而在其它帧上又比 PC 宽松，表现为「偶发断线」。
  根因：gorilla v1.5.3 的具体行为并不都是 RFC 明文：①非法帧按 `RSV1→RSV2→RSV3→(控制帧长度/控制帧 FIN/数据帧插队/孤儿 continuation/未知 opcode)→bad MASK` 的顺序收集文本，`join(", ")` 后发 **1002**（文本截断到 125 字节）；②**不校验最短长度编码**（126 承载 <126 也接受）；③读上限超限发 **1009** 但**不发关闭帧就不读载荷**（见 K-21）；④close 载荷 <2 字节 → 记 **1005**，非法码 → `bad close code N` + 1002，reason 非 UTF-8 → `invalid utf8 payload in close frame` + 1002；⑤默认 close 回声**同码、reason 置空**；⑥`FormatCloseMessage(1005)` 返回**空载荷**；⑦核心层**不校验文本帧 UTF-8**。
  处理：`tools/probe/java/WsLite.java` 逐条照抄，A2-13 直接以它为形状参照；改任何一条都要同步改探针期望。
  影响面：`A2-13`、`A0-3`。

- **K-21 读上限的 1009 关闭帧会被 RST 吞掉**
  症状：同一用例在一侧观察到 `close:1009`，另一侧只看到 `readerr`。
  根因：超限时 gorilla 只发 1009 就返回，载荷留在接收缓冲里，随后 `close` 触发 RST，把刚发出的 1009 一起丢掉。这是 TCP 层噪声，不是协议差异。
  处理：①断言归属分清 —— 「本实现收到超限帧必须发 1009」只由方向一（gorilla 客户端 → 本实现服务端，`expect-close:1009`）与非法帧矩阵的 1009 用例负责；②方向二（本实现客户端 → gorilla 服务端）改用新动词 `expect-close-or-readerr:1009`，看到 1009 或 RST 都算过（对端行为不是我们要对齐的东西）；③正式实现仍照 gorilla「先发 1009 再断」。改完连跑两次 `tools\probe\run.ps1` → `WS 比对: 102 项通过 / 0 项不一致`，`PHASE 0: 已接入探针全部通过`。
  影响面：`A0-3`、`A2-13`、`tools/probe/java/WsProbe.java`。

- **K-22 hijack 之后连接归处理器，且要清掉读超时**
  症状：WebSocket 一升级就立刻 `readerr`；或者会话 20 秒后无故断开。
  根因：①自写 HTTP 层用 try-with-resources 收尾时会把已 hijack 的 socket 关掉；②`net/http` 的 `Hijack` 会清连接上的 deadline，而自写层不主动清就会继承 HTTP 的 soTimeout。
  处理：升级时置 `handedOff` 标志让 `serve` 不关连接，同时在 `hijack()` 里 `setSoTimeout(0)`；升级后的超时由 WS 层自己的 ping/pong 保活决定。
  影响面：`A2-1`、`A2-13`（`HttpLite.serve`/`Response.hijack` 已按此改）。

- **K-23 已发过 close 的一端再回显 close 必然失败**
  症状：主动发起关闭的一方收不到对端的关闭码，只拿到一个普通读错误。
  根因：gorilla 的自定义 close handler 若把 `WriteControl` 的错误返回给读循环，第二次写 close 会得到 `ErrCloseSent`，`CloseError` 就被替换成普通错误。
  处理：回显失败一律忽略并 `return nil`（与 gorilla 默认 handler 的观感对齐）；A2-13 的关闭路径也要按这个口径写。
  影响面：`A2-13`、`A0-3`（`tools/probe/wsclient/main.go`）。

- **K-24 Kotlin 块注释可嵌套，注释里的斜杠星号会吞结尾**
  症状：`store/StoreSchema.kt` 的 KDoc 写了一处路径 `storage` 下的 Go 文件通配写法，编译直接报 `unclosed comment`，整份文件解析失败（A1 提交里就已潜伏，直到有了 kotlinc 才暴露）。
  根因：Kotlin 的块注释按嵌套规则配对，注释正文里出现斜杠紧跟星号会新开一层注释，把外层结束符吃掉。
  处理：注释正文一律避开该组合（用「storage 下的 Go 源码」这种写法）；`scripts/check-kotlin.ps1` 已把这类问题拦在提交前。
  影响面：`android/` 全部 Kotlin 文件。

- **K-25 `isNullOrEmpty()` 之后 `var buf = value` 仍推成可空**
  症状：`HttpProto.checkIfMatch` 先 `if (value.isNullOrEmpty()) return`，下一行 `var buf = value` 里的 `buf` 仍是 `String?`，`buf.trim()` 编译报「only safe calls are allowed」。
  根因：契约（contract）带来的智能转换不会随 `var` 的初始化推断往下传，K2 下稳定复现。
  处理：先 `val raw = value ?: return COND_NONE` 再做判空与 `var buf = raw`；同类写法不要依赖 `isNullOrEmpty` 的契约。
  影响面：`A2-3`（`HttpProto.checkIfMatch`/`checkIfNoneMatch`）。

- **K-26 store 模式必须由写器自己兑现声明长度**
  症状：store 的 `Content-Length` 是打包前算的，若写器按「读到多少写多少」输出，文件在收集后变短就会整包短一截，浏览器报网络错误。
  根因：清单（`ZipEntrySpec.size`）与写入阶段的实际文件长度可能不一致（收集与写入间隔毫秒级，文件可能被删/改）。
  处理：`ZipStreamWriter` 对 store 条目按声明大小写满：不足补零（CRC 同步更新）、超长截断；`scripts/check-zip.ps1` 用一条不存在的文件验证整包长度不变（K-11）。
  影响面：`A2-5`、`A2-7`。

- **K-27 `raw(Char)` 是写单字节，CJK 会被截成低 8 位**
  症状：`/api/list` 里中文文件名变成 `-\u0087 \rW.txt` 这类怪字符，emoji 却完好；A2-6 对拍一次抓出 6 条差异。
  根因：`GoJsonWriter` 里 JSON 语法符号用 `raw(c: Char)` 写单字节是对的，但字符串正文偷懒也走了同一个重载，`U+4E2D` 被 `write(c.code)` 截成 `0x2D`；代理对走的是 `substring` 分支所以不受影响。
  处理：字符串正文一律 `raw(c.toString())`，`raw(Char)` 只用于 `{ } [ ] , : "` 这类 ASCII 语法字符；同类「单字节 writer」都不要接收 `Char` 写正文。
  影响面：`api/GoJson`（A2-6、A2-16 的 HTML/JSON 输出都要复用它）。

- **K-28 离线探针的三个环境坑（native stderr、运行时缺 stdlib）**
  症状：①`check-kotlin.ps1` 在有告警时退出码为 1，报 `NativeCommandError`；②`java -cp out\listcheck probe.ListCheckKt` 报 `NoClassDefFoundError: kotlin/collections/CollectionsKt`；③`check-downloads.ps1` 对拍已打印“完全一致”，退出码却是 1（探针刻意跑非法 kind，真实的 `DownloadRecorder` 把失败诊断写到 stderr）。
  根因：①PowerShell 5.1 在 `$ErrorActionPreference=Stop` 下把 native 进程的 stderr 当致命错误（与具体工具无关）；②`-d` 输出是类目录，不像 `-include-runtime` 的 jar 那样自带 stdlib。
  处理：①调用前临时设 `Continue`、用 `*>&1` 收流，只看 `$LASTEXITCODE`；②运行时 classpath 补 `kotlinc\lib\kotlin-stdlib.jar`（`check-list.ps1` 已按此写）；③把两侧 stderr 落日志文件（`out\a0\godownloads.log`、`kotlin-downloads.log`），判定只看退出码与对拍结果 —— 不要为了清静去删真实实现里的日志。
  影响面：`scripts/check-kotlin.ps1`、`scripts/check-list.ps1`、`scripts/check-downloads.ps1`、后续所有 JVM 探针。

- **K-29 对拍产物必须由程序直写 UTF-8 文件**
  症状：`/zip` 对拍第一次跑出几十条差异，全落在中文文件名与「打包 N 项」上，两侧的乱码还各不相同。
  根因：PS 5.1 把 native 进程的 stdout 按当前代码页（GBK）解码，再按 UTF-8 写文件，CJK 字节被二次编码；只有走管道才会坏，进程自己写文件不会。
  处理：Go 侧加 `-out` 参数直写文件、Kotlin 侧第 2 个参数直写文件，脚本用 `[IO.File]::ReadAllLines($p,[Text.Encoding]::UTF8)` 读；`check-zipdl.ps1` 已按此写。顺带一条口径：deflate 用例的 `body-length` 与记录 `bytes` 必须打 `-`，因为两侧 flate 输出长度本就不同（K-9 的延伸）。
  影响面：`scripts/check-zipdl.ps1`、后续所有带 CJK 字面量的对拍探针。

- **K-30 目录遍历顺序是 UTF-8 字节序，不是 UTF-16 码元序**
  症状：根目录混合条目的 zip 里，`～.txt` 与 `😀.txt` 在两端顺序相反，中央目录整体错位。
  根因：Go `sort.Strings` 按 UTF-8 字节比较（`～`=`EF BD 9E` < `😀`=`F0 9F 98 80`，所以 `～` 在前）；Java/Kotlin 的 `String.compareTo` 按 UTF-16 码元比较（`～`=`FF5E` > `😀`的首代理 `D83D`，所以 `～` 在后）。
  处理：`ZipApi`/`ListApi` 的名字比较一律用 `compareBytes`（`String.toByteArray(UTF_8)` 逐字节无符号比较）；夹具里 `order/` 目录专门放这两个名字做回归。
  影响面：`A2-6`、`A2-7`，后续凡「照 Go `sort.Strings`」的列表都要复核。

- **K-31 zip 中央目录的 external attributes 带平台权限位**
  症状：store zip 的 `Content-Length` 与非 ASCII 名对齐后，`body-sha256` 仍不同，差异藏在中央目录的 38..41 字节。
  根因：Go 在 Windows 上取 `os.Stat` 的 `Mode().Perm()` 得 0666，写进 `(0x8000|perm)<<16`；Android 上 `Files.readAttributes` 得到的是 POSIX 位（默认 0644）。
  处理：`ZipApi` 的权限位走构造参数 `permOf: (File) -> Int`，实机用默认 0644，对拍时探针注入 `0x1B6`（`tools/probe/kotlin-zipdlcheck` 的 `WINDOWS_PERM`）。这是**测试口径**差异，不是实机缺陷。
  影响面：`A2-7`、`A4-2`（双端 diff 需把权限位当平台差异对待）。

- **K-32 Windows 的 `\` 兼作分隔符，安卓不模拟**
  症状：`/zip` 的 `base` 或 `paths` 里写 `sub\a.txt` 时，PC 能收敛到 `sub/a.txt`，安卓侧会当成一个名字里带反斜杠的文件而 404。
  根因：Go `filepath` 在 Windows 上把 `\\` 当分隔符；`share/PathUtil` 只认 `/`。
  处理：不在安卓侧模拟这处平台差异（照「平台导致的不同可接受」处理）；`PathUtil.clean` 保持只按 `/` 切分。若将来要一致，应在两端一起改。
  影响面：`A2-7`、`A6-2` 平台差异清单。

- **K-33 Go 的响应成帧有三条隐藏契约，必须移植进自写 HTTP 层**
  症状：小 JSON 响应在 Kotlin 侧要么少 `Content-Length`、要么无谓分块；而 `/zip` 的 deflate 用例反过来凭空多出 `Content-Length`（Go 侧是 `-`）。
  根因：①`net/http` 给响应套了 2048 字节的 bufio，处理器结束时若缓冲没溢出，就把已写字节数补成 `Content-Length`（`bufferBeforeChunkingSize`）；②`http.Flusher.FlushError()` 会先 `WriteHeader(200)` 再逼 chunkWriter 落头，此时 handlerDone 仍为 false，所以**未声明长度的响应一旦 Flush 就必然是 chunked**（`share/zip.go` 的 deflate 分支正是如此）；③`maxPostHandlerReadBytes = 256 KiB`，且「未读请求体超过它 → 立刻 `Connection: close`」是在**落响应头之前**判定的（`server.go` 的 `unreadDataSizeLocked` 分支），不是写完再断。
  处理：`net/HttpResponse` 加 `SmallBody`（2048 内先攒着，`finish()` 时回填 `Content-Length`；溢出才转 chunked）与 `flush()`（强制从此刻起分块，`ZipApi` 在写 zip 前显式调用）；`HttpServer` 在 `response.finish()` 之前用 `tooMuchUnread()`（`LimitedStream.remaining() > 256 KiB`）置 `closeAfter`，并把 `out.flush()` 提到排空之前，排空失败直接断连。
  影响面：`A2-1`、`A2-7`、`A2-8`，后续所有写响应的 API 都只能走这两条路径之一。

- **K-34 上传失败明细里的 OS 错误文本按平台走，只对齐基名与条数**
  症状：若要求 `/upload` 的 `failed` 数组逐字节 parity，跳平台必挂。
  根因：`saveUploadedFile` 的失败文案是 `fmt.Sprintf("%s（%v）", base, err)`，`err` 来自 `os.Create`/`io.Copy`，Windows 与 Android 的错误字符串不同（`Access is denied.` vs `EACCES (Permission denied)`）。
  处理：对拍只覆盖「非法文件名」这类自产错误（两端都是 `非法文件名`），OS 错误只断言「有 failed、基名对、条数对」。另一条必须照实测的：Windows 上 `os.Create("a.")` 会静默落盘成 `a`，而 `filepath.Base` 回显仍是 `a(2).` —— `trailing-dot-collision` 用例按此对齐（saved 报 `a(2).`，目录里是 `a`）。
  影响面：`A2-8`、`A4-2`。

- **K-35 `filepath.Base` 在 Windows 上回 `\`，安卓侧要按平台分隔符回填**
  症状：`illegal-slash` 用例两端 failed 文案不同（Go 是 `\（非法文件名）`，Kotlin 原实现是 `.（非法文件名）`）。
  根因：Go `filepath.Base("")` / `Base("/")` 剥完尾部分隔符后若为空，返回 `string(filepath.Separator)`；Windows 上就是 `\`，恰好又被 `saveUploadedFile` 判成非法名。
  处理：`share/PathUtil.fileBase` 重写为「先剥尾部分隔符 → 再取最后一段 → 空则返回 `File.separator`」，与 Go 逐平台一致（Android 上是 `/`，非法分支不受影响）。
  影响面：`A2-8`。

- **K-36 下载记账存储层是「有序 KV + Sequence」，不是表问句**
  症状：桌面 JVM 跑不了 `android.database.sqlite`（无 Robolectric、仓库里也没有 sqlite-jdbc），若把 bbolt 的业务函数直接改写成 SQL 问句，A2-9 的语义就无法离线对拍。
  根因：`storage/downloads.go` 的全部语义都建立在 bbolt 的键空间上 —— `!retention` 键存保留条数、8 字节大端 id 作键、`Cursor.Prev()` 向前扫描 8 条找可合并的 preview、`NextSequence()` 发号。改成行存储后，这些都要重新用 `ORDER BY`/自增去表达，极易走样。
  处理：`store/Downloads.kt` 先把 bbolt 抽成 `DownloadBucket`/`DownloadDb`（`nextSequence`/`get`/`put`/`delete`/`entries`/`bucketNames`，bucket 名即设备指纹），业务规则逐行移植进 `DownloadStore`（不碰 SQL）；探针用 `MemoryDownloadDb`（`TreeMap` + `DownloadStore.compareBytes`）。记录值用自定义定长二进制（对外不可见，`/api/downloads` 的 JSON 由 API 层重写），因此不需要 JSON 解析器。**A2-10 的 SQLite 实现只要兑现同一接口，`check-downloads.ps1` 的 328 行对拍就能原封不动地当回归。**
  影响面：`A2-9`、`A2-10`、`A4-2`。

- **K-37 含时间戳的实体与记录只能按归一化后的形状比对**
  症状：`/api/downloads` 的实体直接比字节必挂，连 `body-length` 都对不上。
  根因：时间戳取运行时时钟（Go `time.Now()` 带纳秒 9 位去尾零，Kotlin 探针固定整秒），两侧格式化后的长度本就不同；这不是实现差异。
  处理：探针把 `\d{4}-\d{2}-\d{2}T...` 一律替换成 `TS` 再比较，`body-length` 也按归一化后的字节数比（`godownloads` 的 `normalize` 与 `DownloadsCheck` 的 `STAMP` 同一口径）；验收只要求「`started` 非空、`ended` 不早于 `started`」这类语义。
  影响面：`A2-9`、后续 `ChatRoom`（A2-13）与 `A4-2` 的所有带时间的对拍。

- **K-38 离线验证 Android SQLite：API 替身只管编译，语义靠「录制 + 真库复放」**
  症状：`android.database.sqlite` 在桌面 JVM 上跑不了，本机也没有 sqlite-jdbc（IntelliJ 安装目录里没有），A2-10 的建库与迁移似乎只能「写完就信」。
  根因：Gradle/AGP/SDK 仍缺（K-8），用不了 Robolectric 与真机单测；`SQLiteDatabase` 也不能靠反射伪造 —— 迁移结果本身只有真 SQLite 算得出来。
  处理：拆三层 —— ①`store/SqlSession.kt` 把「执行 / 查询 / 事务 / 关闭」抽成接口，生产实现只包一层 `SQLiteDatabase`（签名照 API 34）；②`tools/probe/kotlin-stub/android/{database/Cursor,database/sqlite/SQLiteDatabase}.kt` **只声明签名**（方法体抛 `UnsupportedOperationException`，不进 APK），让 `check-kotlin.ps1` 在没有 SDK 的机器上也能编译 `store/`；③`tools/probe/kotlin-sqlcheck/SqlCheck.kt` 用「录制会话」在内存模型上跑 `SqliteSchema.initialize` 与 `SqliteDownloadDb`，把每条 SQL 与查询结果写进 `out/a0/sqlsteps.txt`，再由 `tools/probe/pysql/sqlcheck.py`（本机 Python 3.12 自带 sqlite3 3.45）把同一批语句打到真库重放，两边终态快照必须逐行相同。口径要点：内存模型里的默认值必须写 `pragma_table_info` 的**原文**（`DEFAULT ''` 就是两个单引号）；`INTEGER PRIMARY KEY` 留空即自增 rowid，模型要自己算；`ALTER TABLE ADD COLUMN` 的存量行填的是**求值后**的默认值（`system` 而不是 `'system'`）。
  影响面：`A2-10`、`A2-11`、`A2-13`，以及以后所有动 `store/` 的任务。

- **K-39 Kotlin 块注释会嵌套，注释里写 `/gate/*` 会吞掉后半份文件**
  症状：`check-kotlin.ps1` 报 `error: unclosed comment`，行号指向文件末尾；肉眼看内容完全正常。
  根因：Kotlin 的块注释可嵌套（与 Java 不同），KDoc 里出现的 `/gate/*` 中 `/` `*` 恰好又开了一层注释，文件尾部就多出一个未闭合的 `/*`。
  处理：注释里描述前缀一律写 `/gate/`，不要写 `/gate/*`；这类错误只有真编译才能发现，改完注释也要跑 `scripts\check-kotlin.ps1`。
  影响面：全部 Kotlin 源文件与文档注释（A2-11 首次编译即踩到）。

- **K-40 `encoding/json` 解码进结构体的几条口径容易被自写解析器漏掉**
  症状：手写 JSON 解码器与 Go 对同一批请求给出不同状态码，例如顶层 `null`、孤立代理转义、重复键。
  根因：Go 的 `Decoder.Decode(&struct)` 对顶层 `null` 是「不赋值、不报错」；字段值为 `null` 同样保持零值；`"\ud800"` 这类孤立代理会换成 U+FFFD（成对代理才合并）；未知键跳过；第一个值之后的尾随内容不再读。多数手写解析器会把 `null` 当语法错误，或留下 Java 的孤立代理。
  处理：`GateApi.GateScan` 按上述五条实现；对拍在 `gatecases.txt` 放了 `null`、`{"did":…,"did":null}`、`\ud83d\udcf1`、`\ud800` 与未知嵌套键，`check-gate.ps1` 逐行比对。A2-13 的 WS 消息若也要读 JSON，必须复用同一口径。
  影响面：`A2-11`、`A2-13`、`A4-2`。

- **K-41 门禁对拍：随机头像色只比区间，密码页只比「走了密码页」**
  症状：设备快照与密码页响应逐字节比必失败。
  根因：`RandomAvatarColor` 用 `crypto/rand`，两端取值不可能相同；密码页由 `webui.RenderGate` 用真实模板渲染，Kotlin 侧只注入了占位渲染器，HTML 不可能一致。
  处理：`gogate`/`GateCheck` 把 `color` 0..7 归一化成 `auto`、`authorized_at` 归一化成 `TS`；密码页只比「200 + text/html + no-store + 确实走了渲染分支」，其余请求的实体逐字节比。Kotlin 侧用 `GateApi(devices, version, renderPage)` 注入渲染器（A2-16 再接真实 `IndexRenderer`），因此 A2-11 不依赖模板也能对拍。
  影响面：`A2-11`、`A2-12`、`A2-16`。

- **K-42 关闭帧只能发一次，之后再写一律失败（gorilla `ErrCloseSent`）**
  症状：Kotlin 侧在协议错误（1002）之后还会补发一帧 1000 关闭，Go 侧不会；客户端可能先收到 1002 再收到 1000。
  根因：gorilla 的 `WriteControl` 一旦写出 close 就把错误状态置成 `ErrCloseSent`，此后所有写直接失败，读循环收尾时 `stop()` 的那一帧根本发不出去。
  处理：`ws/WsConn` 加 `closeSent` 标志，在写锁内先判「已发过 close 就抛 `IOException("websocket: close sent")`」，写出 OP_CLOSE 后置位；`ChatClient.stop` 只吞这一个异常。
  影响面：`A2-13`、`A0-3`，以及以后所有用 `WsConn` 的服务器端。

- **K-43 握手与读历史对「未登记设备」的默认底色不是一个值**
  症状：同一个未登记 did，`welcome` 里 `color=0`，而 `history` 里该设备消息的 `color=-1`。
  根因：`chat.go` 里 `deviceColor := -1` 是**死代码** —— `DeviceMeta(did)` 未命中时返回零值 `(0, 0)` 把初值覆盖了；而 `SnapshotFor` 是显式 `else { messages[i].Color = -1 }`。同一份代码里两套口径。
  处理：`ChatRoom.deviceMeta` 未登记返回 `0L to 0`，`MemoryMessageStore`/`SqliteMessageStore` 的 `snapshotFor` 未登记回 `no=0,color=-1`，两边注释都注明「照线上行为，不要统一」。
  影响面：`A2-13`（`chat/ChatRoom`、`store/Messages`、`store/SqliteMessageStore`）。

- **K-44 聊天 id 只能单调递增，全局保留默认 1000**
  症状：内存实现按「最大键 + 1」发号，删掉最大 id 后新消息复用了旧 id，后续 id、`oldestId`、未读统计全线错位；默认保留条数也比 PC 少一截。
  根因：bbolt 的 `NextSequence()` 是全桶单调计数器，删除与裁剪都不回退；`messages.go` 的 `defaultChatLimit` 是 1000，而旧 SQLite 实现的默认值是 200。
  处理：`MemoryMessageStore` 用私有 `lastID` 计数器发号；`ChatLimits.DEFAULT_LIMIT = 1000` 同时作为内存实现与 `SqliteSchema.DEFAULT_RETENTION` 的默认值（老库按现存值走，不在迁移里改写）。
  影响面：`A2-13`、`A2-10`。

- **K-45 `read` 不回执、`retention` 回的是 `settings`：事件契约照 `chat.go`**
  症状：按前端脚本猜「已读会回一条 read 事件」「改保留条数回 retention 事件」，两端事件序列对不上。
  根因：`chat.go` 的 `read` 只写设备状态、什么都不回；`retention` 广播的是 `type:"settings"`（带 `limit` 与 `oldestId`）。
  处理：`ChatRoom.handle` 按 Go 的分支写；`chatcases.txt` 里故意在 `read` 之后紧接 `drain`（期望只有 `none`）把这条锁住。
  影响面：`A2-13`、`A4-2`。

- **K-46 真实网卡扫描无法跨语言逐行对拍**
  症状：同一台 Windows 上，Go 的 `netinfo.ScanLANIPv4()` 只看到 `Wi-Fi / 192.168.1.42`，JVM 的 `NetInfo.scanLANIPv4()` 却看到 `wlan0 / 192.168.1.42` 与 `eth13 / 172.20.128.1`，两边连行数都对不上。
  根因：Go 的 `net.Interfaces()` 在 Windows 返回网卡**友好名**（`Wi-Fi`），JVM 的 `NetworkInterface.getName()` 返回**设备名**（`wlan0`）；安卓上只有设备名，而 PC 的过滤与排序规则建立在名字上（虚拟网卡关键字、`PreferredIPIndex` 的选中项比对）。
  处理：`check-netinfo.ps1` 只对拍不依赖网卡名的 `netinfo.PreferredIPIndex`（24 行）；过滤 / 优先级 / 排序改用 `NetInfoCheck` 的 8 项**合成网卡自检**（安卓命名），任一项失败即 `exit 1`。
  影响面：`A2-15`、`A4-2`。

- **K-47 配置文件缺失时 `zip_mode` 是空串，不是 `store`**
  症状：按文档写的「默认 store」实现，新装机器第一次读配置就与 Go 差一个字段。
  根因：`LoadAppConfig` 在文件不存在 / 读失败时**提前 return**，早于端口与 `zip_mode` 的归一；只有「文件在但内容损坏」才会走到归一（`store`）。
  处理：`AppConfigStore.load()` 文件缺失回 `newInstall()`（端口默认、限速默认、`zipMode = ""`），`AppConfigJson.decode()` 负责归一；对拍清单专门放了 `zip_mode` 空串 / `Deflate` / `garbage` 三种。
  影响面：`A2-14`、`A3-1` 的配置读取。

- **K-48 `html/template` 不转 `=` 与反引号，多转一个字符整页就对不上**
  症状：`files.html` 渲染成 141144 字节而 Go 是 141120 字节，首个差异点落在 `&amp;` 之后的那个反引号。
  根因：`html/template` 的文本节点与**带引号**属性值共用 `htmlReplacementTable`（只转 NUL / `"` / `&` / `'` / `+` / `<` / `>`）；`=` 与反引号只出现在「不带引号的属性值」用的 `htmlNospaceReplacementTable` 里。`gate.html` 走 `text/template`，动态值由 `HTMLEscapeString` 先转好（不转 `+` / `=` / 反引号）。
  处理：`MiniTemplate.htmlEscape`（html 语义）与 `htmlEscapeText`（text 语义）分成两张表；`check-webui.ps1` 除比 `len` + `sha256` 外还逐文件比字节，差异时直接报首个差异偏移（摘要相同不代表内容相同）。
  影响面：`A2-16`、以后任何改 `internal/webui/templates` 的提交。

- **K-49 含中文的 `.ps1` 必须带 UTF-8 BOM**
  症状：`powershell -File scripts\check-config.ps1` 报 `The string is missing the terminator`，行号指向文件末尾，肉眼完全正常。
  根因：PowerShell 5.1 对无 BOM 的脚本按 ANSI 代码页（本机 GBK）解码，中文字符的字节被拆开后引号配对错乱。
  处理：新建脚本后立刻补 BOM —— `[IO.File]::WriteAllText($p, [IO.File]::ReadAllText($p,[Text.Encoding]::UTF8), (New-Object Text.UTF8Encoding $true))`，并核对前三字节是 `EF BB BF`。
  影响面：`scripts/*.ps1`（现有脚本均已有 BOM）。

- **K-50 安卓 tag `v*-android` 会同时触发 PC 的 `release.yml`**
  症状：推 `v1.0.1-android` 时两个工作流都会排队，PC 侧那条会为安卓 tag 构建并发布 Windows 产物。
  根因：`.github/workflows/release.yml` 的触发条件是 `tags: ["v*"]`，而 `v1.0.1-android` 同样以 `v` 开头，glob 不区分后缀。
  处理：**不改 `release.yml`**（PLAN §5 A5-2 明确要求“`release.yml` 完全不动”），先按现状接受双触发；`android.yml` 自身用 `v*-android` 保证只接安卓 tag 并产出安卓产物。真要隔离时，在 PC 侧加 `if: "!endsWith(github.ref_name, '-android')"` 或把 tag 改为 `android-v*`，需要两端同时改。
  影响面：`A5-2`，发布流程；与代码行为无关，不影响 A4。

- **K-51 PS 5.1 读 UTF-8 文件必须显式 `-Encoding UTF8`**
  症状：`(Get-Content contract\manifest.json -Raw | ConvertFrom-Json)` 报 `Invalid object passed in, ':' or '}' expected`，肉眼看文件完全正常；同一条命令加上 `-Encoding UTF8` 就成。
  根因：与 K-49 同源（GBK 代码页）：`Get-Content` 默认按 ANSI 解码 UTF-8 字节，一个双字节汉字的尾字节可能恰好吃掉紧跟的 `"`，JSON 字符串就丢了结束引号。
  处理：读任何含中文的文件（`contract/*`、`manifest.json`、对拍产物）一律 `-Encoding UTF8` 或 `[IO.File]::ReadAllLines($p,[Text.Encoding]::UTF8)`；写侧用 `UTF8Encoding($false)`（无 BOM，避免弄脏契约夹具）。`check-contract.ps1` 已按此写。
  影响面：`scripts/check-contract.ps1`、`scripts/check-version.ps1`、后续所有读写 `contract/` 的脚本。

- **K-52 契约夹具必须强制 LF 检出**
  症状：`git add contract` 时每份夹具都报 `LF will be replaced by CRLF the next time Git touches it`；若不管，Windows 重新检出后 `check-contract.ps1` 会报全量漂移。
  根因：仓库 `.gitattributes` 是 `* text=auto`，本机 `core.autocrlf=true`，文本文件检出成 CRLF；而夹具是与「现跑 Go 输出」逐字节比的，Go 写的是 LF。
  处理：`.gitattributes` 加 `contract/** text eol=lf`，入库后 `git add --renormalize contract` 重算；用 `git ls-files --eol contract` 确认每行都是 `i/lf w/lf`。以后任何新增的逐字节夹具目录都要同样声明。
  影响面：`contract/**`、`A4-1`、`A4-2`，以及所有跨机器重录的验收。

- **K-53 安卓工具链：GitHub 与 Maven Central 在本机不可用**
  症状：`gradle wrapper` 报 `Test of distribution url https://services.gradle.org/distributions/gradle-8.7-bin.zip failed`；`gradlew --version` 卡在下载；`assembleDebug` 停在内联 `Downloading https://repo.maven.apache.org/.../kotlin-compiler-embeddable-1.9.24.jar`，Gradle cache 停在 281.5 MB、CPU 空转，`jstack` 显示线程阻塞在 SSL read。另有一种更晚才暴露的形态：`assembleRelease` 走到 `lintVitalAnalyzeRelease` 时解析 `:app:detachedConfiguration1` 失败，报 `Could not HEAD https://dl.google.com/dl/android/maven2/com/android/tools/lint/lint-gradle/31.5.2/lint-gradle-31.5.2.pom > Remote host terminated the handshake`（2026-12-02 12:37 实测 2 分钟后 `BUILD FAILED`）。
  根因：`services.gradle.org` → 307 到 `github.com`，TLS 证书在本机不可信（schannel 报 `SEC_E_UNTRUSTED_ROOT`，Java 报 `SSLTransport.decode`），两条路都断；`repo.maven.apache.org` 实测 25 秒只下 3.3 MB（约 133 KB/s）且中途断流。不是 IPv6 也不是代理问题（本机无 `HTTP_PROXY`）。
  处理：①Gradle 发行版从 `https://mirrors.cloud.tencent.com/gradle/gradle-8.7-bin.zip` 取（134 MB / 3.75 秒），解压后预置进 `~/.gradle/wrapper/dists/gradle-8.7-bin/<hash>/` 并建 `gradle-8.7-bin.zip.ok`，wrapper 就不必再联网；②`android/settings.gradle.kts` 支持 `CANYOU_GOOGLE_MIRROR` / `CANYOU_MAVEN_MIRROR` 两个环境变量，设置后在 `pluginManagement`/`dependencyResolutionManagement` 里插到默认仓库之前，未设置时行为与原来完全一致；本机用 `https://maven.aliyun.com/repository/{public,google}`（实测 21 MB/s）；③`lintVital` 的 `lint-gradle` 也走 `dl.google.com`，所以 `check-android.ps1 -Release` 同样必须带镜像变量（带上后 12:39 复跑 `BUILD SUCCESSFUL in 1m 31s`）——不带时 Gradle 会反复重试这个 jar，这也是上一轮 `check-android` 耗时 10828.7 秒的主因。
  影响面：`A1-1`、`A5-1`、任何在本机跑 Gradle 的操作（含 `assembleRelease` 的 lintVital）；CI（ubuntu）不走镜像，也不受影响。

- **K-54 Kotlin 替身拦不住「Java 侧重载签名收窄」类错误**
  症状：`android/.../MainActivity.kt` 里 5 处 `portEdit.text = config.port.toString()` 在 `scripts\check-kotlin.ps1` 里编译通过，真 `./gradlew assembleDebug` 报 `Type mismatch: inferred type is String but Editable! was expected`（`MainActivity.kt:266/268/269/270/271`）。
  根因：真 Android 的 `EditText` 覆盖了 `TextView.getText(): Editable`，Kotlin 合成属性 `text` 因此要求 `Editable`；替身 `tools/probe/kotlin-stub/android/widget/Widgets.kt` 只能声明 `open var text: CharSequence?` —— 给替身加 `override fun getText(): Editable` 会直接 `unresolved reference: text`（Kotlin 无法用 override 收窄 `var`），所以这个差异在纯 kotlinc 链路里不可表达。
  处理：不再试图让替身「更真」，改为明确划边界 —— 源码优先用 `setText(CharSequence)` 赋值（顺带避开 `text = Int` 命中 `setText(resId)` 重载的运行时 `NotFoundException`），编译级差异交给 `scripts/check-android.ps1` 的真构建兜底。替身侧要同时给出 `setText(CharSequence?)` 与 `setText(Int)` 两个重载，且前者必须加 `@JvmName("setTextChars")` —— 否则与 `var text` 的 setter 撞 JVM 签名（`platform declaration clash`）。**两个脚本不可互相替代**：替身能跑在没有 SDK 的机器上，真构建才能看见 Java 签名。
  影响面：`scripts\check-kotlin.ps1` 的能力边界、所有改动 Android 控件 API 的提交。

- **K-55 `check-all.ps1` 用 `& script | Set-Content` 落日志，失败时日志反而落不下来**
  症状：首次全量门禁 `[2/6] check-contract` 失败后，`check-all` 自己抛 `Cannot find path ...\check-all\check-contract.log` 并直接死掉，后面 4 步一项没跑；能看到的日志文件都是 0 字节。
  根因：两件事叠在一起 ——（1）PowerShell 5.1 里子脚本 `exit N` 会把整条管道拆掉，下游 `Set-Content` 来不及落盘，恰好是「失败」这条最需要日志的分支；（2）`Write-Host` 写的是信息流，`2>&1` 并不合并它，所以即使管道正常，日志也是空的。
  处理：每步改成开子进程（`Start-Process powershell.exe -Wait -PassThru -RedirectStandardOutput/-RedirectStandardError`），退出码取 `$proc.ExitCode`，stderr 跑完并回主日志；展示日志尾部前先 `Test-Path` 并把 `$ErrorActionPreference` 临时改回 `Continue`。验证方式：故意让某步失败，确认 `tools\probe\out\check-all\<step>.log` 有内容且后续步骤照跑。
  影响面：`scripts\check-all.ps1`；任何用「子脚本 + exit 码 + 日志文件」组装的门禁脚本。

- **K-56 `SQLiteDatabase.execSQL("PRAGMA …")` 直接抛异常，`busy_timeout` 从未生效**
  症状：服务一启动就抛 `android.database.sqlite.SQLiteException: Queries can be performed using SQLiteDatabase query or rawQuery methods only.`，面板停在「服务已停止」，`chat.db` 打不开。
  根因：`AndroidSqlSession.execute` 把所有语句都交给 `execSQL`，而 `PRAGMA` 在 Android 的 `SQLiteDatabase` 里必须走查询通道（`rawQuery`），`execSQL` 见到非 DML 直接拒。
  处理：`AndroidSqlSession.exec` 增加 `isPragma` 分支 —— 以 `PRAGMA` 开头的语句改走 `rawQuery(...).use { it.moveToFirst() }`（游标步进一次让语句真正执行），其余仍 `execSQL`；`openSqlite` 改为先把会话建好再 `session.exec("PRAGMA busy_timeout=…")`。设备侧库已验证 `user_version=1`（证明 PRAGMA 赋值经 `rawQuery` 真的生效）。
  影响面：`store/SqlSession.kt`、`store/SqliteSchema.kt` 的全部 PRAGMA，以及今后新增的连接级设置。

- **K-57 前台服务销毁后 `MainActivity` 仍持有旧 `ServerController`，停/启一次就全废**
  症状：面板先「停止服务」再「启动服务」后，`GET /` 仍 200，但聊天室不开、门禁名单读成空，日志是 `清理遗留下载记录失败: attempt to re-open an already-closed object: SQLiteDatabase: /data/user/0/com.iserwa.canyou/files/chat.db`，后续操作连锁报 already-closed。
  根因：`ShareService.onDestroy` 走 `AppRuntime.close()`（关库、置空运行时），而 `MainActivity` 把第一次拿到的 `AppRuntime.controller` 缓存在字段里；`START_STICKY` 重建服务后运行时换成了新实例，面板还在用旧的已关闭连接。
  处理：新增 `liveController()`：每个动作入口（`loadFromConfig`/`refreshStatus`/`refreshIps`/`saveQuietly`/`applyDirectoryChange`/`onPortEdited`/`onToggle`/`saveFromPanel`/`toggleZipMode`）先比对 `AppRuntime.controller` 与缓存字段，不一致就 `AppRuntime.ensure(this)` 并写回。
  影响面：`app/MainActivity.kt`、`app/AppRuntime`；任何在 Activity 里缓存服务实例的写法。

- **K-58 主线程发 HTTP：`SelfEnroll` 抛 `NetworkOnMainThreadException`，A3-5 免密登记从未成功**
  症状：设了访问密码后日志只有 `W System.err: 自身免密登记失败: null`；App 自身 did 访问 `/` 拿到 403，每次都要手动在密码页解锁。
  根因：`ServerController.enroll()` 在 `start`/`save` 的调用栈里（主线程）直接 `HttpURLConnection` 请求 `/gate/unlock`；Android 3.0+ 抛 `NetworkOnMainThreadException`，而该异常没有 message，先去的 `$e` 才看到类名，不带的只能看到 `null`。
  处理：登记整体挪到名为 `self-enroll` 的守护线程（先取 `did`/`password`/`port()`，`port <= 0` 直接跳过），结果只写日志、不阻塞面板；日志改成 `自身免密登记失败: $e` 以便看到异常类名。
  影响面：`app/ServerController.kt`；A3-5 与 A4-4 的 5.1/5.4。

- **K-59 WebView 入口用局域网 IP，会被门禁页的整页跳转当成外部链接**
  症状：点「浏览器打开」后没有留在 App 内，而是弹到系统浏览器（实测落进 `org.chromium.webview_shell.WebViewBrowserActivity`，地址 `http://10.0.2.16:8080/?did=d19…`）。
  根因：`MainActivity` 把面板上给其它设备看的 `address()` 交给 `WorkspaceActivity`；门禁页进站走 `location.replace('/?did=…')` 整页跳转，`PreviewRouting.isLocalService()` 只认 `127.0.0.1`/`localhost`/`::1`，于是这次跳转被 `shouldOverrideUrlLoading` 判成外部链接。
  处理：新增 `workspaceUrl()`，固定 `http://127.0.0.1:<port>`（IP 为空或端口非法时返回空串），`openWorkspace()` 改用它；PLAN §6.4 第 8 条即此口径。
  影响面：`app/MainActivity.kt`、`app/WorkspaceActivity.kt`；任何用「面板地址」打开内嵌页面的地方。

- **K-60 `identity.js` 与 did 注入抢跑：只补 `localStorage` 不重载，内存里的旧 did 永不复位**
  症状：门禁页停在密码表单，而 App 明明已授权；临时日志显示 `can=d1924e35… storage=d1924e35…`（两边一致）却仍停在 `gateForm`。
  根因：`onPageStarted` 注入与 `identity.js` 同时机；输了的时候 `identity.js` 先按浏览器指纹算出一个 did 写进 `localStorage` 并缓存在 `window.CANYOU_DID`。`didScript(false)` 只比 `localStorage` 相等就跳过 `location.reload()`，而页面后续请求用的是内存里的 `window.CANYOU_DID`，永远是指纹值。
  处理：`setDID = true` 时同时写 `localStorage` 与 `window.CANYOU_DID`；`false` 时两个位置任一不一致就补写并 `location.reload()`（`injected` 集合防循环）。`run-as rm -rf app_webview` 强制造出竞态后重开 WebView，直接落在工作区。
  影响面：`app/WorkspaceActivity.kt` 与 `internal/webui/scripts/identity.js` 的配合；A3-4 的 did 桥接、A4-4 的 5.4。

- **K-61 离线替身 `Cursor` 少一个 `moveToFirst`，把「真构建能过」的代码判成编译失败**
  症状：同一次改动里 `check-android` 通过（真 `android.jar`），`check-kotlin` 却报 `SqlSession.kt:40:60: error: unresolved reference: moveToFirst`，`check-contract` 的 12 个对拍脚本连带全红。
  根因：`tools/probe/kotlin-stub/android/database/Cursor.kt` 只声明了当时 `store/SqlSession.kt` 用过的方法；新代码新增 `rawQuery(...).use { it.moveToFirst() }` 后替身缺这个方法。
  处理：替身补 `fun moveToFirst(): Boolean`（签名照 API 34）。今后凡是新增对 Android 框架 API 的调用，先确认替身已覆盖 —— 这是 K-54 同一条边界的两面：替身既可能拦不住真差异，也会把真能编译的调用判假。
  影响面：`tools/probe/kotlin-stub/**`、`check-kotlin`/`check-contract`，以及所有直接调用框架 API 的提交。

- **K-62 A0-3 的 gorilla 探针先记账后回 pong，让「ping-pong 双向」偶发失败**
  症状：`check-all` 的 phase0-probe 偶发 `互通 ping-pong 双向（gorilla 客户端 → 本实现服务端）：go=全部通过 java=FAIL expect-pong -> 期望 pong，实际收到 close:1000`，单跑同一条命令时又通过。
  根因：`tools/probe/wsclient/main.go` 的 ping handler 先 `p.push(ping)` 再 `WriteControl(pong)`；脚本线程被 `expect-ping` 唤醒后立刻 `send-close`，两个 goroutine 并发写，关闭帧偶尔抢在 pong 前面发出。
  处理：改成先 `WriteControl(pong)` 再 `push(ping)`（与 `WsLite` 的 `OP_PING` 分支同序），随后连跑 6 次全过。
  影响面：`tools/probe/wsclient`、`phase0-probe`，以及所有依赖「控制帧先回后记」的探针脚本。

- **K-63 WebView 落不了 `POST /zip`：打包下载永远 405，下载记录照记、文件永不出现**
  症状：工作区全选后点「下载」，通知栏先出现下载图标，随后变成 `Download unsuccessful`；`/sdcard/Download` 没有文件，而下载记录页新增一条 `kind=zip`。`adb root` 后读 `downloads.db` 看到 `status=405`、`errorMsg=Unhandled HTTP response: 405 Method Not Allowed`。
  根因：`files.js` 的打包下载是 `submitZip()` 动态建 `<form method=post action=/zip>` 再 `form.submit()`。WebView 不支持把 POST 响应交给 `DownloadListener`，它只把 URL 交出去，`DownloadManager` 用 GET 重放 `/zip`，`api/ZipApi` 只收 POST，回 `405 打包下载仅支持 POST`。服务端已在 POST 里记了下载记录，文件却从未落盘。
  处理：**不改共享前端**。新增 `app/PostDownload.kt`（注入脚本 + 纯判定逻辑）与 `WorkspaceActivity` 的 `@JavascriptInterface Bridge`：`onPageStarted` 里注入脚本覆写 `HTMLFormElement.prototype.submit`，只拦 `action` 路径恰为 `/zip` 的表单，把表单字段拼成 `urlencoded` 交给 `window.CanyouNative.postDownload`；原生侧 `HttpURLConnection` POST（带 `X-Device-ID`）64 KiB 流式写公共下载目录，`DownloadNaming.fileName` 取名、`PostDownload.uniqueFile` 按 Go `uniqueFilePath` 的 `%s(%d)%s` 去重，`MediaScannerConnection.scanFile` 后发通知。单文件 `<a download>` 与其它表单不受影响。
  影响面：`app/{PostDownload,WorkspaceActivity}.kt`、离线替身 `kotlin-stub/android/{webkit/WebKit,media/MediaScannerConnection}`；`internal/webui` 零改动（`check-pc` 的 `git diff go-pc` 守卫仍为空）。回归：`AppCheck` 7 条（只接管 `/zip`、不接管 `/upload`/`/api/downloads`/`/zipper`、注入脚本特征、`(1)`/`(2)` 递增、`.bashrc` 整名当扩展）+ `check-app.ps1` 3 条接线断言。

- **K-64 `DownloadManager` 任务在 `captive_portal` 判未知网络时永远 `PENDING`**
  症状：模拟器里点单文件下载，通知栏图标出现但进度不动；`downloads.db` 里 `status=192`（`PENDING`）万年不变，无 `errorMsg`。
  根因：`DownloadManager` 只在网络状态为 `VALIDATED` 时才跑任务；AOSP/自定义 AVD 没有可通的 captive portal 探测端点，AndroidWifi 长期停在 `limited connectivity`。
  处理：仅用于模拟器排障——`settings put global captive_portal_mode 0`，必要时 `svc wifi disable`/`svc wifi enable`（或 `cmd wifi connect-network AndroidWifi open`）让网络重新评估为 `VALIDATED`。真机上只要网络正常就不会遇到；这一点写进 `DEVICE-CHECKLIST.md` 7.6b 备注。
  影响面：模拟器验收环境，不改代码；排查下载「无进展」时先看这一项，别误判成 `DownloadManager` 接线错。

- **K-65 WebView 的 `prefers-color-scheme` 恒为浅色：工作区里的「跟随系统」在 App 内形同虚设**
  症状：`cmd uimode night yes` 后 `dumpsys activity activities` 的 `CurrentConfiguration` 已带 `night`、状态栏图标也转白，但工作区页面仍是浅色，主题状态行写「当前跟随系统浅色模式」。
  根因：WebView 的 `(prefers-color-scheme)` 取的是**宿主 Activity 的主题**（`isLightTheme`），不是系统 `uiMode`；`WorkspaceActivity` 一直挂应用主题 `Theme.Canyou`（`android:Theme.Material.Light.NoActionBar`），所以页面里这个媒体查询恒为 `false`。CDP 实测（`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>` + `Runtime.evaluate`）：`{"dark":false,"light":true,"theme":"light","stored":"system"}`。
  处理：新增 `Theme.Canyou.Workspace`（parent `android:Theme.DeviceDefault.DayNight`，`windowActionBar/windowNoTitle/windowLightStatusBar` 在 `values` 与 `values-night` 各一份），只挂给 `WorkspaceActivity`；控制面板继续固定浅色。**仍然没有启用任何 `setForceDark`/algorithmic darkening**，只是让页面的「跟随系统」拿到真实值（PLAN §6.4 第 2 条）。复测 `{"dark":true,"theme":"dark","bg":"rgb(16, 20, 29)"}`；切回 `night no` 后 `rgb(244, 246, 250)`、状态栏图标随之转黑。
  影响面：`AndroidManifest.xml`（`WorkspaceActivity` 的 `android:theme`）、`res/values{,-night}/themes.xml`；今后换窗口主题要重新验证这条媒体查询。WebView 诊断口径：debug 包临时加 `WebView.setWebContentsDebuggingEnabled(true)` 后用 CDP 的 `Runtime.evaluate`（websocket 不能带 `Origin`，否则握手 403）。

- **K-66 通知权限被拒后 App 一句提示都没有：面板写着「运行中」，通知栏却什么都没有**
  症状：模拟器回收 `POST_NOTIFICATIONS` 后打开面板，系统弹窗点「DON'T ALLOW」，面板照旧显示 `● 运行中（8080）`，通知栏没有常驻通知，也没有任何解释。
  根因：`MainActivity` 只调 `requestPermissions(...)`，从未重写 `onRequestPermissionsResult`；而前台服务本身不依赖通知授权（系统只是不显示通知），于是「没提示」会被用户误读成「服务没跑」（A4-4 的 7.1 要求「拒绝后有可读提示」）。
  处理：新增 `onRequestPermissionsResult`：`REQ_NOTIFICATIONS` 被拒时 `toast(Texts.MSG_NOTIFY_OFF)`（「通知未授权：服务仍会运行，但系统不会显示常驻通知」）。这条是安卓独有文案（PC 没有通知权限），不进 `internal/desktop/text.go` 的同字对比；`check-app.ps1` 加一条接线断言，离线替身 `Activity` 补 `onRequestPermissionsResult`。
  影响面：`app/MainActivity.kt`、`app/Texts.kt`、`tools/probe/kotlin-stub/android/app/App.kt`；今后新增运行时权限的拒绝分支同理要给提示。

- **K-67 客户端中断的下载被记成 `done`：`request.aborted` 标得比记账晚一步**
  症状：限速 1 MB/s 下用 `curl --max-time 1` 拉一个 3 MB 文件，下载记录写成 `status=done`、`bytes=2 031 616 / total=3 145 728`——界面上是「完成」，实际只拿到一半。
  根因：`HttpServer` 只在处理器抛出的异常里置 `request.aborted`，而 `ShareServer.serveFile` 的 `finally` 先跑：`tracker.complete(...)` 读到的是 `false` → `done`。Go 侧靠 `request.Context().Err()`（连接断开即取消）没有这个先后问题。
  处理：`HttpResponse` 把写出口包一层，`write`/`flush` 抛 `IOException` 时先置 `request.aborted = true` 再抛出；`tools/probe/kotlin-appcheck/AppCheck.kt` 增加回归用例（限速 + `SO_LINGER(0)` 直接 RST），断言 `status=aborted` 且 `bytes < total`。复测设备端：修复前 `id=10 done 2 031 616/3 145 728`，修复后 `id=11 aborted 1 998 848/3 145 728`。
  影响面：`net/HttpResponse.kt`（所有响应写路径）、`api/ZipApi.kt` 已有自己的 `aborted` 标记不受影响；今后凡在 `finally` 里读传输状态的地方，都依赖这个标志已提前落好。

- **K-68 debug 构建的 WebView 本来就可调试：页面级判据不必改代码重建**
  症状：要给「未读角标」这类纯前端行为取证时，习惯性去临时加 `WebView.setWebContentsDebuggingEnabled(true)` 再打分构建。
  根因：`android:debuggable=true` 的构建默认允许 WebView 内容调试，`/proc/net/unix` 里已经有 `@webview_devtools_remote_<pid>`；只有 release 包才需要显式开关。之前 K-65 的「临时加开关」是多余动作（真正必要的是把 forward 绑到当前 pid）。
  处理：`adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof com.iserwa.canyou)`，再用 CDP 的 `Runtime.evaluate` 读 DOM（本次用 `.toolchain/cdp.mjs`，不入库）。注意：进程重启后旧 forward 会直接「connection closed」，必须按新 pid 重绑。
  影响面：A4-4 里 3.3/7.9 这类页面级条目都可以这样拿到精确读数；release 包不要为了取证留调试开关。

- **K-69 `target="_blank"` 的预览链接在 WebView 里点了没反应：桥接第 5 条在安卓上等于失效**
  症状：工作区点 PDF（`示例文档.pdf`）或文本（`样例二.txt`）文件名，页面毫无反应：不跳转、不弹系统浏览器、也没有 toast。
  根因：`files.js` 对 PDF/HTML/文本预览生成的是 `a.className='blank'; a.target='_blank'`；`WebView` 默认 `setSupportMultipleWindows(false)`，新窗口导航被**整条丢弃**，`shouldOverrideUrlLoading` 不触发，`PreviewRouting` 根本没机会调 `CustomTabsIntent`。用 CDP 把 `target` 去掉再点立刻拉起 `org.chromium.webview_shell`，证明 `openExternally` 本身没问题。
  处理：新增 `BrowserLinks.clickScript()`，在 `onPageStarted` 注入捕获阶段点击拦截：命中 `a.blank` 就 `preventDefault()` 并 `CanyouNative.openExternal(el.href)`；`Bridge.openExternal` 回到 UI 线程调 `openExternally`（JS 桥线程没有 Looper）。只拦 `a.blank`，媒体预览（`a.preview`）与下载（`a.dl`/`a[download]`）各走原路；`internal/webui` 零改动。`check-app.ps1` 加「桥接 5：a.blank 点击转原生」断言。修复后点 `样例二.txt` 与 `示例文档.pdf` 均一次点击即外部打开（AOSP 上是 `webview_shell`，真机为 Chrome Custom Tabs）。
  影响面：`app/{BrowserLinks,WorkspaceActivity}.kt`；今后页面里任何 `target="_blank"` 链接都依赖这层注入，改 `files.js` 的预览类名要同步检查。

- **K-70 `check-all` 在 `check-android` 之后永远不往下走：`Start-Process -Wait` 连 Gradle daemon 一起等**
  症状：外层已打印 `[5/6] check-android ...`，而 `tools/probe/out/check-all/check-android.log` 早就写完 `BUILD SUCCESSFUL` 与「Android 构建检查通过」；外层却停在 `[5/6]` 十几分钟不进 `[6/6]`，进程空闲、WMI 里找不到它自己的子进程。
  根因：每步用 `Start-Process -Wait` 包一层子 powershell，而 PowerShell 的 `-Wait` 语义是「等该进程**及其全部后代**」；`check-android` 里全新 JDK 的 `gradlew` 会拉起 Gradle daemon，daemon 默认空转 3 小时才退出，于是外层等的是一个不会很快退出的进程。之前没触发是因为 daemon 已经存在、被复用（不是这一步的后代）。手动 `gradlew --stop` 后外层立刻恢复并跑完 `[6/6]`，坑位得到确认。
  处理：`scripts/check-all.ps1` 改用 `System.Diagnostics.Process`：`UseShellExecute=false` + 异步读两个输出流 + `$proc.WaitForExit()` + `$proc.ExitCode`，只等这一步的 powershell。**中间试过 `-PassThru` + `$proc.WaitForExit()`，在本机 PS 5.1 上 `$proc.ExitCode` 恒为空串（实测 `exit 3` 读回 `[]`），会把成功当失败**，所以停在 .NET `Process` 这一版；顺手把子进程输出统一存 UTF-8（`Write-Host` 走控制台 936 码页，直接重定向拿到的是 GBK 字节）。
  影响面：`scripts/check-all.ps1`；今后凡「用 `Start-Process` 包一层子进程再等」的脚本都不要用 `-Wait`，也不要用 `-PassThru` 读退出码。

- **K-71 `compileSdk`/`targetSdk` 升到 35：AGP 8.5.2 只告警，真正要处理的是 Android 15 的强制 edge-to-edge**
  症状：`android/app/build.gradle.kts` 一直是 `compileSdk 34` / `targetSdk 34`（自骨架提交 `3ba05a1` 起），与 Spec Phase 1 要求的 `targetSdk 35` 不符；直接改成 35 后又冒两个新问题：`platforms;android-34` 不够用、Android 15 上窗口会顶到状态栏下面。
  根因：AGP 8.5.2 的「已测到 compileSdk 34」只是告警（`WARNING: We recommend using a newer Android Gradle plugin to use compileSdk = 35`），构建不受影响；但 `targetSdk 35` 会让 API 35 设备强制 edge-to-edge，而本机只有 API 34 的 AVD，无法验证 inset 布局。另一个隐坑：`values-night/themes.xml` 里的同名 style 是整份替代资源，window 属性必须在那里重复一份。
  处理：①`compileSdk = 35` / `targetSdk = 35`（`minSdk 29` 不变）；②`platforms;android-35` 装进本机 SDK，`check-android.ps1` 的平台包检查从 `android-34` 换成 `android-35`；③`res/values/themes.xml` 与 `res/values-night/themes.xml` 各加 `android:windowOptOutEdgeToEdgeEnforcement=true`，先把 Android 15 的强制 edge-to-edge 关掉、保持与 API 34 实测一致的外观（Android 16 只对 `targetSdk ≤ 35` 继续认这个开关，升到 36 后必须改成真正的 inset 布局）；④验证：`check-android.ps1` → `BUILD SUCCESSFUL` + `前端资产比对：20 个，不一致 0 个`，`aapt dump badging` → `compileSdkVersion='35' targetSdkVersion='35'`、`sdkVersion:'29'`，装回 API 34 模拟器后面板与工作区渲染正常（`● 运行中（8080）`、目录页两张卡片、底部文件/消息切换）。
  影响面：`android/app/build.gradle.kts`、`res/values{,-night}/themes.xml`、`scripts/check-android.ps1`；Android 16 真机已在 `targetSdk 35` 上验证开关仍生效（2026-12-04 S23），**`targetSdk` 升到 36 后必须改成真正的 inset 布局**。补验：曾因磁盘不足回滚过 API 35 镜像与 AVD（`Not enough space to create userdata partition. Available: ~4.8 GB, need 7372.80 MB`，该镜像的 data 分区固定 6 GiB、模拟器按 1.2 倍预分配，且每次启动会把 `config.ini` 的 `disk.dataPartition.size = 2G` 覆写回 `6442450944`；`-partition-size` 只影响 system 分区）。静态补证（2026-12-02）：`aapt2 dump resources -v app-release-unsigned.apk` 里 `style/Theme.Canyou` 只有一条 `0x0101069a=true`，`style/Theme.Canyou.Workspace` 的 `()` 与 `(night)` 两份都含 `0x0101069a=true`；用 `platforms/android-35/android.jar` 的 `aapt2 dump resources` 核对该 ID 即 `attr/windowOptOutEdgeToEdgeEnforcement`，可确认开关真的进了产物。
  设备侧补证（2026-12-03，磁盘腾到约 15 GB 后）：装 `system-images;android-35;default;x86_64`（约 1.7 GB）、建 AVD `canyou35` 并成功启动；在 API 35 上通过 WebView DevTools 读到工作区 `innerHeight=754` dp，等于 `2340/2.75=851.6` 减去状态栏 49.5 与导航栏 48，`env(safe-area-inset-top)=0`，面板标题未被状态栏遮挡——`windowOptOutEdgeToEdgeEnforcement=true` 在 Android 15 上确实让窗口退出强制 edge-to-edge。截图 `api35-panel.png` / `api35-workspace.png`；明细并入 `DEVICE-CHECKLIST.md` §11。
  真机补证（2026-12-04，Galaxy S23 / Android 16 / API 36，`targetSdk 35`）：同一开关在 Android 16 上**仍然生效**——`Theme.Canyou` 与 `Theme.Canyou.Workspace` 都退出强制 edge-to-edge。CDP 读数：深色 `innerH=738`（= `screen.height 780` − 状态栏 27 − 导航栏 15 CSS px）、`env(safe-area-inset-top/bottom)=0`、`theme=dark`、`bg=rgb(16, 20, 29)`；浅色同视口、`bg=rgb(244, 246, 250)`。截图 `real-workspace-a16(-light).png`（过程图，不入库）。**修正口径**：该开关不是「Android 16 起一律失效」，而是「Android 16 只对 `targetSdk ≤ 35` 继续认」；等 `targetSdk` 升到 36 才必须改成真正的 `WindowInsets` 布局。

- **K-72 中断过的门禁会留下孤立子进程，让 `check-pc` 的 2 秒窗口用例假红**
  症状：同一份 Go 代码（与 `go-pc` 字节一致）连续跑出 `--- FAIL: TestBandwidthDoesNotBlockControlRoutesOrChat (2.94s)` → `bandwidth_test.go:99: 既有下载未即时解除限速`，而单独 `-count=10` 又 10/10 通过。
  根因：上一轮被 `Stop-Process` 杀掉的 `check-all` 只结束了外层，`check-pc.ps1` + `go test ./...` 成了孤儿进程继续跑（最长的 `tests/build` 要 299 s）；新一次门禁与它抢 CPU，而该用例在解除限速后只用 2 秒窗口判「既有下载立即完成」。另外 `Stop-Process` 只杀单个 PID，不像 `taskkill /T` 那样管子孙。
  处理：`scripts/check-all.ps1` 入口加并发守卫（`Get-CimInstance` 找不到其它 `check-*.ps1` 才开跑，否则打印 PID 并 `exit 2`）；手工收尾时先 `Get-CimInstance Win32_Process` 查 `check-*.ps1` / `go.exe test` / `test.exe`，再逐个 `Stop-Process`。
  第二种形态（2026-12-02 实测）：同一秒起了两个门禁实例（`.toolchain/gate8.log` 与 `gate11.log` 的 `CreationTime` 都是 11:36:45），其中一个在 `== 契约回归失败：1 项 ==` 停下并点名 `check-chat.ps1`，而**同一份代码单独跑 `check-contract.ps1 -ParityOnly` 全绿**——`check-chat.ps1` 要真监听端口、靠时序判帧，两个实例同时跑必假红。
  第三种形态：外层 `check-all.ps1` 卡在 `$proc.WaitForExit()` 不动。判据是「外壳进程还活着但 CPU 不涨、它已经没有子进程、`gate*.log` 停在上一步的 `[n/6] ...`」——子进程已退出，但它拉起的孙进程仍持有重定向管道句柄，`ReadToEndAsync()` 永远等不到 EOF。此时杀掉重跑即可，不必等超时。2026-12-03 再复现一次：`check-android` 的 Gradle 早已 `BUILD SUCCESSFUL in 2m 14s`，外层却空等约 14 分钟，`check-android` 合计 966.3 秒；在同一 shell 里 `cd android && ./gradlew --stop` 后外层随即收尾，整条门禁 `== 全部离线验证通过：6 步，总 2104.1 秒 ==`。**更省事的收尾**：跑门禁期间别起第二个 Gradle 构建——`gradlew --stop` 会连正在用的 daemon 一起停掉。
  影响面：任何本地门禁重跑；遇到「只在全量门禁里失败、单跑通过」的时限敏感用例，先查机器上有没有旧门禁残留、有没有第二个门禁实例；`.toolchain/check-all-final*.log`、`gate*.log` 并存就是并发过的证据。

- **K-73 换网后通知与面板停在旧地址：通知每 3 秒只重读落盘 IP，没有重新扫网卡**
  症状：真机关 Wi-Fi 后，常驻通知与面板仍显示 `http://<旧 Wi-Fi IP>:8080`，而该地址已不可达；手动点「刷新」才恢复。与 PLAN §6.5「切换 Wi-Fi / IP 变化后地址与二维码自动刷新」不符。
  根因：`ShareService.statusText()` 每 3 秒只把 `config.selectedIp` 应用到已有的 `ips` 列表上，不调用 `AndroidNetInfo.scan`；`MainActivity.refreshIps()` 只在 `onResume` 与手动按钮时执行，系统换网不会触发。
  处理：①`statusText()` 每个 tick 都重新 `AndroidNetInfo.scan(this)`，再用 `NetInfo.preferredIndex(ips, config.selectedIp)` 选地址；②`MainActivity` 注册 `ConnectivityManager.registerDefaultNetworkCallback`（`onAvailable`/`onLost`/`onLinkPropertiesChanged`）→ `refreshIps(saveOnSelect=false)` + `refreshStatus()`，`onDestroy` 注销；`saveOnSelect=false` 保证系统事件只刷新展示，不覆盖用户手动选中的 IP。
  影响面：`app/ShareService.kt`、`app/MainActivity.kt`；探针 stub 同步补 `Activity.isFinishing/isDestroyed` 与 `ConnectivityManager.NetworkCallback` 的注册/注销。验证：真机 §12 的 6.1/6.2/6.3（关 Wi-Fi → 「未找到局域网IP」、恢复 → 回原地址、开热点 → 一个 3 s 周期内切到热点地址）；`check-kotlin.ps1` 与 `check-app.ps1`（133 项）通过。

- **K-74 One UI 8 把「划掉最近任务」升级为强制停止：`stopWithTask=false` 不生效**
  症状：Galaxy S23（Android 16 / One UI 8）从最近任务划掉 Canyou 卡片后，进程与前台服务一起消失，主机 `GET /` 立即连不上；而 AOSP 模拟器上划卡后 pid 不变、服务仍在。
  根因：系统退出记录 `ApplicationExitInfo #0 pid=2062 reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) status=0 description=stop com.iserwa.canyou due to MARs #2`——三星的 MARs 策略直接把包 force-stop。`android:stopWithTask=false` 只约束「任务被移除时是否回调 `onTaskRemoved`/停服务」，挡不住厂商直接杀进程。
  处理：没有公开 API 能阻止 force-stop，本次不改代码；恢复路径依赖重新打开 App（`onResume` 发现服务未运行则按落盘配置重启，等同 1.6）。文档在 `DIFFERENCES.md` §3 与 `DEVICE-CHECKLIST.md` §12 记明；模拟器的 1.4「通过」只在 AOSP 成立。可提示用户在三星最近任务里「保持打开/锁定」应用，但未实测，不作为验收判据。
  影响面：`DEVICE-CHECKLIST.md` 1.4、`DIFFERENCES.md` §3。

- **K-75 息屏后进入 Doze：进程与前台服务都在，但网络整体不可达**
  症状：Galaxy S23 息屏 60 s 与 10 min 两次从主机下载均 `STATUS=000`；同一时刻 `pid=6512`、`ShareService isForeground=true`、`isFrozen=false`、cgroup 只是 `freezer:/frozen` 的挂载点；手机本机 loopback `nc` 与 `adb forward` 也全部 000，随后 adb 掉线。`mWakefulness=Dozing`，`cmd deviceidle whitelist` 里没有该包。
  根因：Android Doze 会挂起网络访问；前台服务只保证进程不被杀，不免除 Doze 的网络限制。本次还叠加了「电池保护上限 80%」——USB 不再充电（`AC powered=false`），系统按纯电池供电更快进入深度 doze。
  处理：本次不改代码。缓解写在 `DIFFERENCES.md` §3 与清单 §12：系统设置里把 Canyou 设为「不受限制 / 不优化电池」，或保持充电/屏幕常亮；若要产品内解决，需评估 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 引导 + `WifiLock`/partial wakelock 的组合，属行为变更，须另立任务并真机复验。验收口径：默认省电设置下 1.5 记「不通过（系统 Doze）」，不算应用缺陷。
  影响面：`DEVICE-CHECKLIST.md` 1.5、`DIFFERENCES.md` §3；`targetSdk` 升级时一并复核。

- **K-76 手机全局 VPN（Clash TUN）会拦掉主机到 8080 的入站连接，看着像服务没起来**
  症状：真机首次测试时主机 `curl http://<手机 IP>:8080/` 超时、`Test-NetConnection` 为 `False`，但手机侧服务 `isForeground=true`、端口在监听；主机 ping 手机约 125 ms 而手机 ping 主机仅约 3 ms（绕代理的特征）。
  根因：手机开着 ClashMi（`com.nebula.clashmi`）全局 TUN——`tun0` 为 `172.19.0.1/30`、NetworkAgent 标记 `VPN CONNECTED`，`Uids {0-99999}` 全部走 VPN；其转发规则丢弃/劫持了主机到手机 8080 的入站 TCP。
  处理：`adb shell am force-stop com.nebula.clashmi` 后主机 TCP 立即恢复。测局域网前先关全局代理，或在 VPN 里给局域网/本机地址放行；属测试环境前提，不是应用缺陷。已写入 `DEVICE-CHECKLIST.md` §12 的环境说明。
  影响面：真机联调与用户支持口径；排查「主机连不上手机」时先看 `ip addr show tun0` 与 VPN 状态，别误判成 doze 或服务崩溃。

## 进度日志

追加式，倒序。格式：`日期 | 任务 ID | 做了什么 | 验证命令与结果 | 遗留`。

- 2026-12-06 | A3-3（主页目录卡片背景与图标真机补验） | 主页目录快捷入口从普通容器改为既有 `listCard()`，复用白色 16dp 圆角背景与裁切，不改间距、自适应、点击逻辑或配置；将背景改动与上一轮图标更新一并保留数据安装到已重连 S23 | `check-android` / `check-kotlin` / `check-app` EXIT=0，Gradle `BUILD SUCCESSFUL`（13s），APK 6.61 MB、共享资产 20/0 差异；设备/本机 APK SHA-256 一致。真机匿名化截图目检背景，目录点击进入设置、主页滑动位置不变、三页完整输入/按钮与无滚动检查通过；安装及交互前后配置 SHA-256 不变，当前进程未见致命异常。系统应用信息页目检彩色品牌图标，活动服务通知引用静态品牌资源；回到主页，原运行服务保持运行。AVD 同 APK 重拍归档 `docs/images/android-panel-light.png`（目录行为白卡、地址虚拟、目录值脱敏 `Shared folder`），`DIFFERENCES` §5 外观行更新 | 未提交/推送；本轮未重测多尺寸矩阵、键盘或传输，未重跑此前取消的契约检查；真机卡片截图仅保存在本地，最终视觉由用户验收

- 2026-12-05 | A3-3（桌面同源应用与通知图标） | 查证 Windows 窗口与 EXE 均使用 `internal/assets/favicon-128x128.ico`；由该原图生成带安全留白的自适应启动图标与静态单色通知 PNG，补清单 `icon`/`roundIcon`，`ShareService` 替换系统下载动态图标，离线 R 替身与两条接线断言同步。未改原始 ICO、PC 代码、共享 Web 资产、真实下载进度图标或通知刷新逻辑 | `check-kotlin` / `check-app` / `check-android` EXIT=0，Gradle `BUILD SUCCESSFUL`，APK 6.61 MB、资产 20/0 差异；AVD 覆盖安装后系统应用信息页显示原始彩色图形，常驻通知显示同源单色图形，`dumpsys notification` 的活动通知图标匹配新资源；匿名化截图在本地，交互验证前后配置一致，服务继续运行。初次通知抓取早于通知可见时机、通知页面误触二维码脱敏守卫，修正验证范围后取证通过 | S23 无线调试已离线，mDNS 未发现目标设备，尚未将本次图标版安装到真机；未提交/推送，未重跑用户此前取消的契约检查

- 2026-12-05 | A3-3（地址同行与无滚动自适应） | 将协议/IP/端口合并为单行自适应文字；移除三页 `ScrollView`，由 `PanelPage.onMeasure` 按实际窗口切换紧凑/短屏/横向分栏，缩放二维码、压缩装饰留白，主操作与输入仍至少 48dp；设置键盘 `adjustResize`，同步离线替身和两条接线断言 | `check-kotlin` / `check-app` / `check-android` EXIT=0，APK 6.61 MB，共享资产 20/0 差异，`git diff --check` 通过；AVD 320×568dp、568×320dp、800×1280dp、360×780dp/1.3 倍字号三页均验证无滚动、完整地址与输入/按钮尺寸，小屏真实滑动前后位置不变。先发现 568dp 宽横屏未触发分栏、主页按钮被裁切，降低宽屏阈值并压缩短屏服务条/卡片留白后复测通过；横屏三页、平板主页和放大字号设置截图已目检。S23 保留数据安装最终 APK，安装包 SHA-256 与本机构建一致，三页滑动与设置/限速键盘通过；一次 UI 自动化未找到导航，重新确认前台后补测通过。首次安装前后配置指纹一致；最终复验发现 ZIP 已由 `store` 变为 `deflate`，只将该字段在内存换回旧值即匹配原指纹，来源未确定，未回写覆盖当前选择，其他字段一致；当前进程未见致命异常，返回主页。AVD 分辨率/density/font_scale 已恢复，匿名化归档 `docs/images/android-panel-light.png` 重拍，`DIFFERENCES` §5 同步 | 未提交/推送；未重跑用户此前取消的契约检查，未改 PC 或共享 Web 资产；未覆盖任意极小分屏、任意大字号、真机横屏与文件传输，最终视觉由用户验收

- 2026-12-05 | A3-3（连接中心原生落地与真机安装） | 用户要求将候选设计传输到真机；仅重排原生 Views 与视觉资源，保持启停/即时端口更新/目录选择/打包即时保存/本机 WebView 逻辑，共用文案与 Web 资产不变；输入强调色统一蓝色 | `check-pc` / `check-kotlin` / `check-app` / `check-android` EXIT=0，Gradle `BUILD SUCCESSFUL`，APK 6.60 MB、资产 20/0 差异；契约检查调用被用户取消未执行。无线 ADB 在 Galaxy S23 保留数据覆盖安装并冷启动成功，三页导航、主页目录快捷入口、数字键盘、蓝色输入手柄及键盘下滚动到保存验证通过；配置文件 SHA-256 与安装前一致，当前进程无 `AndroidRuntime` 崩溃，结束回主页未运行态。AVD 同 APK 验证启停、打包切换/保存并恢复原模式，归档 `docs/images/android-panel-light.png` 重拍；真机截图仅在本地脱敏保存，二维码/IP/路径已遮盖 | 未提交/推送；用户尚未验收最终视觉；未在真机改变字段或运行服务，本轮未重测横屏/大字号/文件传输

- 2026-12-05 | A3-3（连接中心候选预览，未落地） | 用户要求继续设计；保留主页/设置/限速，重新安排主次与内容比例：服务状态从二维码卡中独立、主页面扫码与地址纵向组织、增加已有目录功能入口；设置按目录/连接分组；限速分为两组双列输入与打包单选项。交互预览为会话托管 HTML，不在仓库，不触及真实设备、系统剪贴板或网络 | 浏览器验证导航、启停模拟、复制提示、空值/超限拒绝、小数保存、模拟数据跨页保持与端口校验；320/375/1140px 检查无横向溢出、按钮高度均至少 48px，控制台未见错误；`present_visualization` 已保存候选快照 | 仅候选设计；未修改 Android 源码，未执行构建或真机安装；需用户评审后再决定是否实现，视觉预览不替代 APK 真机验收

- 2026-12-05 | A3-3（连接票据真机外观复验） | 无线 ADB 连接 Galaxy S23（Android 16，1080×2340，480dpi），`adb install -r` 保留数据覆盖安装当前 debug APK，`am start -W` 冷启动成功；逐页打开主页/设置/限速并检查实际截图，未见文字截断或系统栏遮挡；聚焦限速数字输入框后，保存按钮与导航随可用区域上移、未被键盘遮挡，未输入或保存配置，最终返回主页未运行态 | 安装 `Success`、启动 `Status: ok`；当前进程最近 150 条日志范围内未见 `AndroidRuntime` 致命异常；三页截图 `.toolchain/shots/s23-ticket-{home,settings,bandwidth}-redacted.png`（真实 IP、二维码、目录在内存中遮盖后才落盘）与键盘截图 `.toolchain/shots/s23-ticket-keyboard.png` 已目检；本轮仅安装/交互验证与文档回填，未改源码或重跑全量门禁 | 视觉观察：主页/设置页下方留白偏多，输入光标仍是系统默认绿色；本轮未测启停、实际传输、横屏或大字体，不扩展为全功能通过

- **2026-12-05 | A3-3（面板视觉重定：连接票据） | ①反馈：此前「柔和品牌」方向仍显花（二维码卡片带阴影脏边、浮动胶囊导航、粗体标题过重），决定整体重排而非继续打补丁②定稿配色收敛为灰白底 `#F4F5F7` / 白卡 / 发丝线 `#E5E7EB` / 墨 `#111827` / 单一强调蓝 `#2563EB`，全局面板零阴影零渐变；主页 `buildTicketCard()` 只有一张票据卡：左侧 120dp 二维码白框，右侧等宽 IP 与「端口 8080」，44dp「复制地址」（浅蓝底蓝字）与「浏览器打开」（白底发丝边）双按钮，发丝分隔线后为卡内 52dp 实心启停按钮（运行中墨色停止 / 未运行强调蓝启动）③设置页 `addSettingRow()`：32dp 灰底图标圆 + 15sp 中黑标题 + 12sp 灰副标题 + 右置内嵌字段（`#F4F5F7` 底、10dp 圆角），上传目录/本机 IP 用文字动作 + chevron；限速页为 11sp 表头 + 92dp 等宽输入 + 下划线打包模式页签（2dp 强调条）+ 置底白字蓝底保存；底部导航改为 60dp 平底白条 + 1px 顶线，仅图标/文字着色，去掉胶囊与投影④`themes.xml` 窗口/状态栏/导航栏统一 `#F4F5F7` 并保持浅色系统栏图标；新增 `Theme.Canyou.Dialog`（蓝 accent + 白底）替换默认 teal 的 IP 选择弹窗；离线替身补 `AlertDialog.Builder(Context, themeResId)` 与 `R.style`⑤行为层原样保留：`onToggle`/`saveFromPanel`/`chooseZipMode`/`copyAddress`/目录选择/网络监听/配置收集未动，`Texts.kt` 文案不变⑥AVD `canyou35` 逐项复验：主页运行/空闲、设置页、限速页、IP 切换 `10.0.2.16↔10.0.2.15`、打包 `deflate`/`store` 切换、保存并应用、强杀重启后保持运行与地址，logcat 无崩溃 | `check-kotlin.ps1` → `Kotlin 编译检查通过`；`check-app.ps1` → EXIT=0、`check ok` 134 项；`check-android.ps1`（带镜像）→ `BUILD SUCCESSFUL`、`app-debug.apk: 6.58 MB`、`前端资产比对：20 个，不一致 0 个`；归档图 `docs/images/android-panel-light.png` 用 AVD 重拍（`10.0.2.16` / 8080 / 运行中），`DIFFERENCES` §5 外观与导航行同步 | 只改安卓外壳与文档，`internal/webui` 共享资产零改动；真机本轮未复测外观；`A4-4`（8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` inset）与 `A5-2` 推 tag + 4 secrets 仍需外部条件

- **2026-12-05 | A3-3（面板分页重做：主页/设置/限速） | ①需求：所有设置与主控挤在一页太长，改为分页②`MainActivity.buildRoot()` 改为「页容器 + 底部页签」：页容器占满剩余高度，三页各一个 `ScrollView(fillViewport)` 只显示当前页；底部页签栏为 1dp 分隔线 + 白底 + 三个等宽页签（激活态品牌蓝粗体 + `BRAND_SOFT` 胶囊，未激活 `MUTED`，均带水波纹）③主页 = 蓝色主卡（状态胶囊/等宽地址/172dp 二维码/启停/复制与浏览器打开）+ `Texts.GROUP_QR` 居中提示；设置页 = 目录/上传目录/IP/端口/密码；限速页 = 四项限速 + 保存并应用 + 打包直装④新增 `TAB_HOME/TAB_SETTINGS/TAB_BANDWIDTH` 三个安卓独有文案（PC 无分页控件，不进同字对比，`AppCheck` 28 条断言不受影响）⑤`onSaveInstanceState` 保存当前页签，旋转后保持；离线替身补 `Bundle.putInt/getInt` 与 `Activity.onSaveInstanceState`；`check-app.ps1` 新增 1 条「底部页签分页」接线断言（133 → 134）⑥真机验证（Galaxy S23 / Android 16）：三页签切换、旋转后仍停在设置页、启停（未运行 → 启动服务 → 运行中 8080）、打包模式切换（打包直装 ↔ 打包压缩）并恢复原值⑦归档图 `docs/images/android-panel-light.png` 用 AVD `canyou35` 重拍；`DIFFERENCES` §5 新增「导航」行并同步外观/文案行 | `check-kotlin.ps1` → `Kotlin 编译检查通过`；`check-app.ps1` → EXIT=0、`check ok` 134 项；`check-android.ps1`（带镜像）→ `BUILD SUCCESSFUL`、EXIT=0；`check-all.ps1` → `== 全部离线验证通过：6 步，总 1157.1 秒 ==`（`check-pc` 294.7s / `check-contract` 770.4s / `check-version` 1.8s / `check-kotlin` 54.8s / `check-android` 10.8s / `phase0-probe` 24.5s） | `internal/webui` 共享资产零改动；`A4-4` 真机项（8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` inset）与 `A5-2` 推 tag + 4 secrets 仍需外部条件

- **2026-12-05 | A3-3（控制面板视觉重做） | ①问题：原生面板是自上而下的裸控件列表（灰底、默认 Material 按钮、无层次），观感差②`MainActivity.buildRoot()` 重写为扁平卡片式：外层 `ScrollView(fillViewport)` + `#F5F7FB` 底色，三张卡——蓝色主卡（22sp 标题 + 状态胶囊、16sp 等宽地址、172dp 二维码白卡、52dp 高白底红字「停止服务」/蓝底白字「启动服务」、半透明白「复制地址 / 浏览器打开」双按钮）、白色圆角「设置参数」卡（查看/上传目录行 + 品牌色 chip、整行 IP 下拉 + 「刷新」文字按钮、端口/密码圆角输入框）、「传输限速」卡（四项限速输入 + tonal「保存并应用」+ outlined「打包直装」）③全部自绘 `GradientDrawable`/`RippleDrawable`，零阴影（`setStateListAnimator(null)`）+ 按压水波纹；未引 material-components/Compose；`Texts.kt` 一条未改、字段清单不变（28 条同字断言仍过）④`themes.xml` 补 `windowBackground`/`statusBarColor`/`navigationBarColor = #F5F7FB` 与浅色系统栏图标，面板仍固定浅色⑤离线替身同步扩展：`tools/probe/kotlin-stub` 新增 `Drawable`/`GradientDrawable`/`RippleDrawable`/`ColorStateList`/`Typeface`/`PorterDuff`/`TextUtils` 与 `View`/`TextView`/`ImageView`/`ScrollView` 方法，`check-kotlin` 保持全绿⑥真机验证（Galaxy S23 / Android 16 / API 36）：运行态/空闲态、滚动查看设置与限速卡、「复制地址」toast「已复制」、停止→启动服务恢复（`isForeground=true`）均正常⑦归档图 `docs/images/android-panel-light.png` 用 AVD `canyou35` 按新面板重拍（`uiautomator` 核对运行中 8080 / `10.0.2.16` / `Download`），`DIFFERENCES` §5 外观行同步 | `check-kotlin.ps1` → `Kotlin 编译检查通过`；`check-app.ps1` → `check-app.ps1：通过`（含在 `check-contract` 内）；`check-android.ps1`（带镜像）→ `BUILD SUCCESSFUL in 3s`、`产物 app-debug.apk: 6.57 MB`、`前端资产比对：20 个，不一致 0 个`、`Android 构建检查通过`；`check-all.ps1` → `== 全部离线验证通过：6 步，总 1034.6 秒 ==`（`check-pc` 264.3s / `check-contract` 681.9s / `check-version` 1.7s / `check-kotlin` 47.2s / `check-android` 10.5s / `phase0-probe` 28.9s）；真机命令与截图见 `.toolchain/shots/`（过程图，不入库） | 只改安卓外壳与文档，`internal/webui` 共享资产零改动；`A4-4` 真机项（8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` inset）与 `A5-2` 推 tag + 4 secrets 仍需外部条件

- **2026-12-04（晚） | A4-4（真机补 7.5 / 8.3 / 2.8） | ①7.5：工作区点 `示例文本.txt` → `topResumedActivity=com.android.chrome/…CustomTabActivity`，工具栏带标题、正文渲染正常②8.3：Samsung Internet 首次启动需过两级隐私同意（勾「全选」→「同意」），之后目录页正常渲染文件列表/上传入口/底部「文件/消息」页签③2.8：Chrome「上传文件」→「选择文件」首次会先弹相机/麦克风授权（拒绝即可）→ DocumentsUI/我的文件选 3.2 MB JPG → 悬浮窗绿色「上传成功」，文件落 `Download/CanyouUpload/示例照片.jpg`（3 360 551 B）；另用 CDP 构造 `File` 直连 `/upload` 复核 `{"ok":true,…}`④测试产物清理：删 `示例文本.txt`、上传副本与 `/sdcard/ui-*.xml` dump，保留空的 `Download/CanyouUpload`（当前配置的上传目录）⑤恢复设备：`cmd uimode night yes`、`svc power stayon false`、移除 `adb forward`、重开 ClashMi 并连上（规则模式）、关闭测试标签页 | 真机命令与截图见清单 §12；本次仅文档改动 | 8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` inset 布局仍未覆盖

- **2026-12-04 | A4-4 + A3-1（Galaxy S23 / Android 16 真机首测，K-73/K-74/K-75） | ①装 `targetSdk 35` debug APK 后跑清单：1.1/1.2 启动服务 → `isForeground=true foregroundId=1 types=0x40000000`、通知 `http://192.0.2.18:8080`、主机 `GET /` `200 / 132 827 B`；1.3 Home 后仍可访问；1.6 划卡被杀后重进 App 自动恢复（`pid=6512`）②K-71 在 Android 16 上复测：CDP `innerH=738` = `screen.height 780` − 状态栏 27 − 导航栏 15，`env(safe-area-inset-top/bottom)=0`，深 `bg=rgb(16, 20, 29)`、浅 `rgb(244, 246, 250)`，确认开关对 `targetSdk ≤ 35` 仍生效③换网实测发现应用缺陷（K-73）：关 Wi-Fi 后通知与面板停在旧地址；修 `ShareService.statusText()` 每 tick 重扫网卡 + `MainActivity` 注册 `registerDefaultNetworkCallback`（`saveOnSelect=false`，系统事件不覆盖用户选择），复测 6.1 关/开 Wi-Fi 与热点地址自动切换、6.2 「未找到局域网IP」、6.3 主机接热点 `200 / 132 827 B` ④1.4 **不通过**：One UI 8 划卡=`FORCE STOP`（`reason=10 subreason=21`、`due to MARs #2`），`stopWithTask=false` 无效（K-74）；1.5 **不通过**：息屏后 `mWakefulness=Dozing`，进程与前台服务仍在但主机/loopback/USB forward 全部 000，电池保护上限 80% 使 USB 不充电（K-75）；2.7 `Content-Length 2 147 483 649` → `413` + `Connection: close`；7.1 三星通知弹窗与全文件权限生效，SAF 不能选 `Download` 根目录；7.8 深浅色；8.2 Chrome 打开目录页（下载/预览/视频拖动未逐项走）⑤文档回填：清单新增设备行 ③ 与 §12、`STATUS` 新增 K-73/K-74/K-75/K-76（K-76：手机全局 Clash TUN 会拦主机入站 TCP，首次连不上即此因）并更新当前焦点/运行环境/A4-4、`DIFFERENCES` §3 补厂商与 Doze 口径、K-71 与 themes 注释改为「Android 16 对 `targetSdk ≤ 35` 仍生效」 | `check-kotlin.ps1` → `Kotlin 编译检查通过`；`check-app.ps1` → `check ok` 133 项、RC=0；`check-android.ps1`（带镜像）→ `BUILD SUCCESSFUL in 7s`、`产物 app-debug.apk: 6.5 MB`、`前端资产比对：20 个，不一致 0 个`、EXIT=0；真机命令输出见 `DEVICE-CHECKLIST.md` §12 | 8.1 iOS Safari、8.3 Samsung Internet、2.8 外部浏览器上传、7.5 Custom Tab 外观、3.1/3.2 双机聊天、`targetSdk 36` 的 `WindowInsets` 布局仍未覆盖；设备在 1.5 复测后掉线，待重新连接后补 8.3/2.8/7.5；`A5-2` 推 tag + 4 secrets 仍需外部条件

- **2026-12-03 | A4-4 + A0-4（API 35 模拟器补 K-71 设备侧验证） | ①磁盘腾到 ~15 GB 后重装 `system-images;android-35;default;x86_64`（下载 1.7 GB，`sdkmanager` EXIT=0）建的 AVD `canyou35` 首次即启动成功（userdata 约 7.4 GB），补上了此前只能留给真机的 Android 15 窗口验证②在 API 35 上装 debug APK 后冒烟：面板「启动服务」→ `dumpsys activity services` `isForeground=true foregroundId=1 types=0x40000000`、通知渠道 `canyou.share`；`GET /` `200 / 132 821 B` chunked no-store、内联资产 1 `<style>` + 8 `<script>`；`/api/list`、单文件下载 `200 / 12 B`、zip store `200`（ASCII 146 B、中文名 176 B 可解压）③K-71 设备侧取证：`WorkspaceActivity` 是 `exported=false`，API 35 上 shell `am start` 报 `SecurityException: Permission Denial … not exported from uid`，改从面板「浏览器打开」按钮进；经 WebView DevTools 读 `innerHeight=754` dp = `2340/2.75=851.6` − 状态栏 49.5 − 导航栏 48，`env(safe-area-inset-top)=0`，面板标题不被系统栏遮挡，确认 `windowOptOutEdgeToEdgeEnforcement=true` 生效④深浅色在 API 35 复核：深 `data-theme=dark`/`rgb(16, 20, 29)`、浅 `rgb(244, 246, 250)`⑤按 `check-all` 跑全量门禁时再次踩到 K-72 第三种形态：`check-android` 的 Gradle `BUILD SUCCESSFUL in 2m 14s` 后外层空等约 14 分钟，`gradlew --stop` 后收尾⑥文档回填：`DEVICE-CHECKLIST.md` §11 增 4 行 API 35 结果 + `am start` 备注，把 K-71 从「未覆盖」移出、只留 Android 16 起的 inset；`STATUS.md` 当前焦点/A4-4 行/K-71/K-72/运行环境同步 | `sdkmanager` EXIT=0；`dumpsys activity services` → `isForeground=true types=0x40000000`；`curl` → 见上各项；CDP `{"theme":"light","bg":"rgb(244, 246, 250)","innerH":754,"dpr":2.75,"safeTop":0}`、深色 `{"theme":"dark","bg":"rgb(16, 20, 29)"}`；`check-all.ps1` → `== 全部离线验证通过：6 步，总 2104.1 秒 ==`（`check-android` 966.3 秒，其中约 14 分钟为 daemon 句柄空等） | A4-4 真机专属条目（真实 Wi-Fi/热点、外部手机浏览器、iOS/厂商浏览器、厂商 ROM 拦截、Android 16 inset）仍 `blocked`；`A5-2` 推 tag + 4 secrets 仍需外部条件

- **2026-12-02 | A0-4 + A5-1 + A4-4（收尾门禁：清掉并发实例后逐项复跑，K-53/K-72 各多一种形态） | ①先解开上一轮「check-contract/version/kotlin 日志 mtime 停在 08:2x」的疑点：`.toolchain/check-all-final6.log` 记录了一次 08:13:33 起跑、11:31:42 收尾的完整六步 `== 全部离线验证通过：6 步，总 11889 秒 ==`（其中 `check-android` 10828.7 秒），之后的 `gate10`(10:41)/`gate8`(11:36)/`gate11`(11:36) 都是被截断的重跑，`check-pc.log` 10:59:26 是 gate10 覆写的，08:2x 那三份反倒是 final6 的产物②当时机器上确有两个门禁并行（`gate8`/`gate11` 同一秒 11:36:45 启动）：`gate8` 在 `== 契约回归失败：1 项 ==` 停下并点名 `check-chat.ps1`；`gate11` 的 `check-contract` 子进程结束后外壳反而挂在 `$proc.WaitForExit()`（无子进程、CPU 不涨、日志停在 11:48:21）。逐个 `Stop-Process` 清空后，在 HEAD `813b785` 上**单实例**逐项复跑③`-Release` 暴露 K-53 的新触发点：`lintVitalAnalyzeRelease` 要 `com.android.tools.lint:lint-gradle:31.5.2`，直连 `dl.google.com` 报 `Remote host terminated the handshake`④K-71 补静态证据：从产物里核对 edge-to-edge 退出开关（设备类验证仍归真机） | `check-version.ps1` → `版本对拍通过：11 个样本`（EXIT=0）；`check-kotlin.ps1` → `Kotlin 编译检查通过`（EXIT=0）；`check-contract.ps1 -ParityOnly` → `== 契约回归通过 ==`（含 `check-chat.ps1`，证明 gate8 那次是并发假红）；`check-android.ps1 -Release`（带镜像）→ `BUILD SUCCESSFUL in 1m 31s`、`产物 app-debug.apk: 6.3 MB`、`前端资产比对：20 个，不一致 0 个`、`产物 app-release-unsigned.apk: 5.26 MB`、`Android 构建检查通过`、EXIT=0；`tools\probe\run.ps1` → `报文比对: 54/54 用例完全一致`、`WS 比对: 102 项通过 / 0 项不一致`、`PHASE 0: 已接入探针全部通过`、exit=0；本轮两次 `check-pc` 在 HEAD 上分别 669 秒 / 672.6 秒通过；不带镜像的 `-Release` 复现失败：`lintVitalAnalyzeRelease FAILED` + `Remote host terminated the handshake`（2m6s）；随后两次整链复跑（提交 `6fcec56`）：`gate12` 跑到 `check-kotlin` 被宿主的 1680 秒上限截断，前三步 `check-pc 535.2s` / `check-contract 1045.5s` / `check-version 2.5s` 全绿；`gate13` 跑完六步中的五步（`check-pc 492.3s`、`check-contract`、`check-version`、`check-kotlin`、`phase0-probe 65.4s` 全绿，总 1647.4 秒），唯一失败项 `check-android` 退出码 1、7.1 秒——日志里是 `Illegal character in path at index 42: https://maven.aliyun.com/repository/google `，即我在 `cmd` 里用 `set VAR=value && …` 传参带了尾随空格，不是仓库代码问题；改用 PowerShell 变量重设后同一提交上 `check-android.ps1` 全绿；另按 `android.yml` 原样重放版本注入 + `assembleRelease`（targetSdk 35）→ `BUILD SUCCESSFUL in 1m 3s`、`versionCode='1000001' versionName='1.0.1.0'`，`dist/Canyou-android-v1.0.1.apk` 刷新为 5 515 075 字节 | 仍未拿到「一次不被打断」的六步汇总行：本机完整一轮约 1800–1900 秒，超过单次前台调用的 1680 秒上限，而 `Start-Process`/WMI 脱离控制台的后台进程会被控制台 Ctrl+C 或宿主回收带走（gate13 之后两次后台尝试都死在第 1 步）；`A4-4` 真机项与 `A5-2` 推 tag 仍需外部条件；坑位 K-53/K-72 已补新形态

- **2026-12-02 | A6-1 + A6-2 + A4-4（Spec 逐条审计与文档收口） | ①按 Spec 逐条比对当前工作树，找出并修掉三处偏差：Phase 5 要求 README 补「允许安装未知来源应用」步骤（两份 README 都没有）→ 补进「安卓客户端」小节；Phase 6 要求「系统要求」由「仅支持 Windows」改为 Windows 与 Android 10+（原文档两行自相矛盾）→ 改成「桌面版仅 Windows；手机版 Android 10（API 29）及以上」，并在 README 里点名三条平台差异（无防火墙提示/无托盘/SAF）；Spec 要求 `AGENTS.md` 是 30 行以内入口（实为 55 行）→ 压到 30 行②`DIFFERENCES.md` 补两行：UI 依赖（平台 `Theme.Material` + 自绘控件，未引 `material-components`/Compose，对应 PLAN Phase 1 的「Views + Material」）与分发（侧载 APK + 未知来源开关，与原有 GitHub Releases 行合并）③顺手验了 `android.yml` 的 YAML：`yaml.safe_load` 可解析，`jobs=contract/build-release`、触发含 push+workflow_dispatch④尝试用 API 35 模拟器补 K-71 的 Android 15 验证：镜像装好但 AVD 起不来（`need 7372.80 MB`、本机仅 ~4.8 GB 空闲），已回滚镜像，结论并入 K-71 | `(Get-Content AGENTS.md).Count` → 30；`python -c "yaml.safe_load(...)"` → `jobs: ['contract','build-release']`；`git log` 见 `fd084a2`；软件代码未改动（上一轮 `check-all` 6 步全绿 1253.5 秒 仍适用） | 真机项与 `A5-2`（推 tag + 4 个 secrets）仍需外部条件；`A4-4` 保持 `blocked`

- **2026-12-02 | A1-1 + A4-4（SDK 级别对齐 Spec：升 35、K-71） | ①审计 Spec Phase 1 发现 `android/app/build.gradle.kts` 仍是 `compileSdk 34` / `targetSdk 34`（自骨架提交 `3ba05a1` 起），与要求的 35 不符；选择真升级而不是在文档里记偏差②`JAVA_HOME` 指到 `C:\Users\duzhou\.jdks\corretto-17.0.10` 后 `sdkmanager "platforms;android-35"` 装成功（默认 shell 里的 corretto-11 会让 sdkmanager 报 invalid）③代码侧 `compileSdk = 35`、`targetSdk = 35`（`minSdk 29` 不变）：AGP 8.5.2 对 35 只打印「recommend newer AGP」告警，构建与产物不受影响；真问题是 `targetSdk 35` 让 Android 15 强制 edge-to-edge，而本机只有 API 34 的 AVD 无法验证 inset 布局，于是 `res/values/themes.xml` 与 `res/values-night/themes.xml` 的每个 style 各加 `android:windowOptOutEdgeToEdgeEnforcement=true` 显式退出强制模式（night 下同名 style 是整份替代资源，不重复声明就会丢开关），注释里写明该开关从 Android 16 起失效、届时必须改成真正的 WindowInsets 处理④`scripts/check-android.ps1` 的平台包检查从 `platforms\android-34` 换成 `platforms\android-35`；`Permissions.kt` 的注释把「写权限 targetSdk 34 起不授予」改正为「30 起」⑤四份文档同步：`PLAN.md` A1-1 产出/验收加 SDK 级别与 badging 断言、`STATUS.md` 工具链现状与 A1-1 看板行、`DIFFERENCES.md` §6 新增「SDK 级别」行、`DEVICE-CHECKLIST.md` 把 Android 15/16 的 edge-to-edge 列入「未在模拟器覆盖」并补外观验收口径⑥API 34 模拟器实装复验：面板 `● 运行中（8080）`、字段/二维码/地址齐全，进工作区目录页两张卡片、底部文件/消息切换正常（过程中误点把「打包直装」切成「打包压缩」、又停了一次服务，均已恢复） | `check-android.ps1` → 仅有 `WARNING: We recommend using a newer Android Gradle plugin to use compileSdk = 35`、`BUILD SUCCESSFUL in 2m`、`产物 app-debug.apk: 6.3 MB`、`前端资产比对：20 个，不一致 0 个`、`Android 构建检查通过`；`aapt dump badging` → `compileSdkVersion='35' targetSdkVersion='35'`、`sdkVersion:'29'` | **Android 15/16 真机上的 edge-to-edge 与 inset 表现仍未验证**（本机无 API 35+ 设备），归 A4-4 真机项；坑位 K-71

- **2026-12-02 | A4-4（门禁可靠性：假失败定位与 K-72） | ①run4/run5 连续两次在 `check-pc` 报 `--- FAIL: TestBandwidthDoesNotBlockControlRoutesOrChat`（`bandwidth_test.go:99 既有下载未即时解除限速`），而 Go 代码与 `go-pc` 字节一致②`Get-CimInstance Win32_Process` 查出上一轮被杀的 `check-all` 只死了外壳，`check-pc.ps1`（PID 12500）+ `go test ./...`（3668）成了孤儿还在跑，run5 读到的那份失败日志其实是旧进程 3:58:17 写的；逐个 `Stop-Process` 清空后同一份代码全绿，单跑 `-count=10` 也 10/10 通过，确认是负载敏感的时限用例③`check-all.ps1` 入口加守卫连翻三次车：按 `check-all.ps1` 字面匹配＝把外层启动命令（自己）拦下，门禁瞬间 exit 2、日志 0 字节；排除祖先链又踩到本机 WMI 偶发 `Access denied`（祖先集为空）再次误杀，且 `HashSet` 单元素被 PowerShell 展开成 `Int32` 报 `Contains` 不存在；终版改为**只告警不拦截**、正则只认单个步骤脚本名，并附 `go.exe/test.exe` 带 `test` 参数的告警 | 单跑 `go test ./internal/server -run TestBandwidthDoesNotBlockControlRoutesOrChat -count=10` → `ok 4.684s`；机器清空后全量门禁六步全绿（见下一条） | `Stop-Process` 只杀单个 PID，不像 `taskkill /T` 管子孙；中断门禁后要按 PID 逐个清干净再重跑；坑位 K-72

- **2026-12-02 | A4-4（最终代码重跑门禁、K-70） | 在 K-65..K-69 全部落地的代码上重跑 `scripts\check-all.ps1`：首轮 check-pc 360.5s、check-contract 731.9s、check-version 3.2s、check-kotlin 55.7s 全绿后 `[5/6]` 停住不动——check-android 自己的日志已经 `BUILD SUCCESSFUL`，外层却在等它的 Gradle daemon，记 **K-70**；`gradlew --stop` 后外层恢复，check-android 517.1s（其中约 8 分钟是被 `-Wait` 拖住的空等）。修法：`check-all.ps1` 不再用 `Start-Process -Wait`，改成 `System.Diagnostics.Process`（两流异步读 + `WaitForExit()` + `ExitCode`，输出统一存 UTF-8）；中间试过的 `-PassThru` 在本机 PS 5.1 上 `ExitCode` 恒为空串，会把成功当失败，已弃用。改完在最终代码上复跑，`[5/6]` 不再停留 | 首轮：`== 全部离线验证通过：6 步，总 1699.8 秒 ==`；复跑：`== 全部离线验证通过：6 步，总 1253.5 秒 ==`（check-pc 405.7s / check-contract 743.8s / check-version 2.1s / check-kotlin 50.6s / check-android 17.4s / phase0-probe 33.8s），入口未打印并发告警 | 真机项（真实 Wi-Fi/热点、外部手机浏览器、iOS/厂商浏览器、Chrome Custom Tab 外观、Android 15/16 窗口外观）仍 blocked；坑位 K-70/K-72

- **2026-12-02 | A4-4 + A3-4（7.5 新标签页预览、K-69） | ①按清单补 7.5：目录页点 `示例文档.pdf`（`a.blank`）**什么都没发生**；用 CDP 把 `target` 去掉再点立刻拉起 `org.chromium.webview_shell`，定位为 WebView 默认 `setSupportMultipleWindows(false)` 丢弃新窗口导航、`shouldOverrideUrlLoading` 不触发，记 **K-69**②修法放在原生侧：`BrowserLinks.clickScript()` 捕获阶段拦 `a.blank` → `CanyouNative.openExternal` → `CustomTabsIntent`，只拦 `a.blank`（媒体预览与下载不动），`internal/webui` 零改动；`check-app.ps1` 新增桥接 5 接线断言③重建（清掉旧 APK 强制重打包，`classes3.dex` 里能搜到 `__canyouBlankLinks`）后重装：点 `样例二.txt`、`示例文档.pdf` 各一次即切到外部浏览器（`topResumedActivity=org.chromium.webview_shell/.WebViewBrowserActivity`，AOSP 无 Chrome，真机为 Custom Tabs），txt 正文可见 | `gradlew :app:assembleDebug` exit=0、`check-app.ps1` 全绿；CDP 读数 `{"injected":true,"bridge":true}`；截图 `s75-fixed.png` / `s75-pdf-fixed.png`（过程图，不入库） | 真机只剩 Chrome Custom Tab 外观差异；坑位 K-69

- **2026-12-02 | A4-4（3.3 未读角标、K-68） | ①工作区停在文件页，主机以另一台 did（`bbbb…`）连 `/ws/chat` 发消息：两处 `[data-unread]` 由 `hidden=true` 变 `hidden=false text="4"`，再发一条 `3→4`，确认逐条 +1；②点「消息」后两处角标 `hidden=true text="0"`；面板开着时再发一条不再增长；以本机 did（`d1924e…`）重连读到 `welcome.lastRead=8`（= 当时最大消息 id）、`welcome.unread` 缺省 0，说明已读水位线真写回了服务端；③取证方式：debug 构建的 WebView 默认开 DevTools，`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>` + CDP `Runtime.evaluate` 直接读 DOM，不用改代码重建（**K-68**，之前误以为要临时加 `setWebContentsDebuggingEnabled`） | 命令输出：[{"hidden":false,"text":"3"}…] → `4` → `[{"hidden":true,"text":"0"}]`，`{"welcomeLastRead":8,"historyIds":[1,2,3,5,6,7,8]}`；截图 `.toolchain/s33-badge.png`（过程图，不入库）；该条已从清单「未覆盖」移除 | 真机项（真实 Wi-Fi/热点、外部手机浏览器、iOS/厂商浏览器、2 GB+ 上传）仍 blocked；坑位 K-68

- **2026-12-02 | A4-4 + A2-3（下载记账、限速、聊天与打包语义，K-67） | ①限速双层实测：`config.json` 改成单客户端下载 1 MB/s / 总 2 MB/s 后单连接 963 526 B/s；同机并发 2 个下载各≈0.57 MB/s（两连接共享同一份 IP 额度，与 `internal/bandwidth/limiter.go` 的 `peerKey` 同源），顺手把清单 2.4 的旧判据「每连接 1 MB/s」改正；限速四项设 0 后 11 539 043 B/s②查 4.4 发现 **K-67**：`curl --max-time 1` 中断的下载被记成 `done`（`bytes=2 031 616 / total=3 145 728`），根因是 `HttpServer` 在处理器异常里才置 `request.aborted`，而 `serveFile` 的 `finally` 先收尾；修法是 `HttpResponse` 包裹写出口，`IOException` 时先置标志再抛，并在 `AppCheck.kt` 加回归用例（限速 + `SO_LINGER(0)` → `status=aborted bytes=32768/4194304`）；重装后设备端复测 `id=11 aborted 1 998 848/3 145 728`（修复前 `id=10 done`）③补 4.5/4.6/4.7：进行中记录 `delete` 删不掉、`retention=2` 后连下 3 次只剩 2 条、有 `running` 时 `clear` 清成 0 条④补 2.1/2.3：`Download/bulk` 600 个文件 `POST /api/list` → `200 / 82 526 B`、`items=600`；`zip_mode=deflate` → `Transfer-Encoding: chunked` 且落盘 zip 可解压⑤补 3.2：两端 WS 实测「删除=主表真删 + 广播，两台都看不到」与「隐藏=设备级 tombstone，另一台仍可见」，清单 3.2 的旧判据写反了，已改⑥补 6.1 模拟器侧：`svc wifi disable/enable` 后服务一直 `isForeground=true`、`GET /` 仍 200（AVD IP 不变，换网段仍需真机） | `scripts\check-app.ps1` 全绿（新增「中断的下载记为 aborted」两断言）；`scripts\check-all.ps1` → `== 全部离线验证通过：6 步，总 1306.5 秒 ==`；`gradlew :app:assembleDebug` exit=0 后重装复测；全部测试文件（`Download/bulk`、`lim3m.bin`）已清理，`config.json` 恢复默认（四项 10 MB/s、`store`） | 真机项（真实 Wi-Fi/热点、外部手机浏览器、iOS/厂商浏览器、2 GB+ 上传）仍 blocked；坑位 K-67

- **2026-12-02 | A4-4 + A3-4 + A3-2（预览合并、深色跟随 K-65、系统授权弹窗 K-66） | ①补 4.3：push 一张 1×1 `pic.png` 到 `Download/示例`，重开工作区后对同一张图预览两次（每次先按返回键关预览）→ 下载记录只多出 **1** 条 `预览打开 pic.png 预览 · 70 B 完成`（5 分钟合并窗口生效），总数 6 条②查 7.8：`cmd uimode night yes` 后系统配置已是 `night`（`dumpsys activity activities` 的 `CurrentConfiguration` 带 `night`），但工作区仍浅色——临时开 `WebView.setWebContentsDebuggingEnabled(true)`，`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>` + CDP `Runtime.evaluate` 测得 `{"dark":false,"light":true,"theme":"light","stored":"system"}`，确认是 WebView 看宿主 Activity 主题（`Theme.Material.Light`）而不是系统 `uiMode`，记 **K-65**③修：新增 `Theme.Canyou.Workspace`（parent `android:Theme.DeviceDefault.DayNight`，`windowLightStatusBar` 在 `values`/`values-night` 各一份）只挂给 `WorkspaceActivity`，控制面板仍固定浅色、仍未启用任何 ForceDark；复测 `{"dark":true,"theme":"dark","bg":"rgb(16, 20, 29)"}`、切回 `night no` 后 `rgb(244, 246, 250)` 且状态栏图标随之转黑；临时调试开关已回退④改判 7.1 可在模拟器覆盖：`pm revoke … POST_NOTIFICATIONS` 后重开面板→系统弹窗点「DON'T ALLOW」→修复前零提示，记 **K-66** 并修（`onRequestPermissionsResult` 拒绝分支 `toast(Texts.MSG_NOTIFY_OFF)`，离线替身补 `onRequestPermissionsResult`，`check-app.ps1` 加接线断言），重建后复测抓到 toast；`appops set … MANAGE_EXTERNAL_STORAGE deny` 后点「启动服务」→toast「需要「所有文件访问」权限…」+ 跳系统 `All files access → Canyou (dev)`，注意 `Uid mode: allow` 与 package 级 `deny` 并存时要显式 `appops set … allow`；恢复后 `isForeground=true foregroundId=1 types=40000000`、通知 `channel=canyou.share` 回来、`GET /` 200 / 141018 B | 深色/浅色各一张过程截图（`.toolchain/shots/a4-4-ws-{dark,light}.png`）；7.1 过程图 `.toolchain/shots/a4-4-perm-{notif-denied,notif-hint,storage-2,storage-3,restore}.png`；`gradlew :app:assembleDebug` exit=0 后 `install -r -g` 重装复测 | 真机项（真实网络/外部浏览器/iOS/厂商 ROM）仍 blocked；坑位 K-65/K-66

- **2026-12-02 | A4-4 + A3-4（模拟器补齐与 K-63） | ①把模拟器能覆盖的条目继续跑完：1.3 Home 后 `isForeground=true` 且 `GET /` 仍 200、1.4 划卡后 pid 不变仍可访问（`stopWithTask=false`）、1.5 息屏 10 分钟（`mWakefulness=Asleep`，60 s 时从主机下载 `200 / 22 B`，10 分钟后 `isForeground=true` / `END-GET=200`）、1.6 `kill -9` 后 4 秒内 `START_STICKY` 拉起新进程（`7186 → 7498`）、7.10 软键盘（`mInputShown=true`，输入框与发送键可见、发消息成功）②UI 全链路复核上传：面板 SAF 选上传目录（系统弹「允许访问」）→ 工作区「上传文件」→ `onShowFileChooser` 拉起系统选择器 → 选 `示例文件.txt` → 「上传成功」，服务端落盘 `示例文件(1).txt` 22 B（重名 `(1)` 递增），事后清理③下载记录页 4 条（单文件 22 B + 3 条打包 2 文件 372 B）与 K-63 前后对照④发现并修 **K-63**：WebView 不落盘 `POST /zip` 响应，`DownloadListener` 只拿到 URL，`DownloadManager` 用 GET 重放得 405，下载记录照记、文件永不出现；改为注入脚本拦 `HTMLFormElement.prototype.submit` + `@JavascriptInterface` 原生 POST 流式落盘（`internal/webui` 零改动）⑤记录 **K-64**（`DownloadManager` 要 `VALIDATED` 网络，模拟器 `captive_portal_mode=0` 后才跑） | `check-kotlin.ps1` → `Kotlin 编译检查通过`；`check-app.ps1` 全绿（含新增 7 条 `PostDownload` 与 3 条接线断言）；`scripts\check-all.ps1` → `== 全部离线验证通过：6 步，总 1207.1 秒 ==`（check-pc 369.7s / check-contract 731.9s / check-version 2.1s / check-kotlin 50.6s / check-android 18.3s / phase0-probe 34.4s）；重装调试包后复测：`/sdcard/Download/Canyou-20261202-015307.zip` 372 B、`zipfile` 校验 `BAD=None`、2 条目、通知 id=1001「已保存到下载目录」 | 真机项仍 blocked；坑位 K-63/K-64

- **2026-12-01 | A4-4 + A6-3（收尾：门禁与密码路径） | ①`check-all.ps1` 全量复跑暴露两处真问题：离线替身 `Cursor` 缺 `moveToFirst`（K-61：`check-android` 通过、`check-kotlin`/`check-contract` 全红）、A0-3 探针先记账后回 pong 导致 `ping-pong 双向` 偶发失败（K-62，gorilla 侧两个 goroutine 抢写），均已修②把 `app/build.gradle.kts` 的调试版本名回退从 `0.1.0` 改成 `dev`（与 PC `var Version = "dev"` 同字），重装 APK 后密码页显示 `Canyou 共享 · dev`，重拍 `android-gate.png`③补做密码页真实链路：面板设 `demo1234` → 无 did `GET /` 403 / 34 B、本机 did `GET /` 200 / 132 821 B（K-58 的免密登记在真密码下确实生效）、外部浏览器输对密码进目录页且 `allowed_devices` 新增 `Android-1`、新 did 发错误密码 `POST /gate/unlock` 403 且不新增记录、最后清空密码回到 `password_hash: ""` | `scripts\check-all.ps1` → `== 全部离线验证通过：6 步，总 1154.9 秒 ==`（check-pc 346.5s / check-contract 700.8s / check-version 2.2s / check-kotlin 48.6s / check-android 27.4s / phase0-probe 29.4s）；`tools\probe\run.ps1` 连跑 6 次 exit=0；`aapt2 dump badging` → `versionName='dev'` | 真机条目与 `A5-2` 仍待外部条件；坑位 K-61/K-62

- **2026-12-01 | A4-4 + A6-3（模拟器实测） | 用 AVD `canyou34`（`pixel_5` / AOSP `android-34` default x86_64 / emulator 37.3.10 / WHPX / `-no-window -gpu swiftshader_indirect`）把清单能在模拟器上覆盖的部分跑完：①`adb install -r -g` 后 `am start` 确认无 `AndroidRuntime:E`，`dumpsys activity services` 为 `ShareService isForeground=true foregroundId=1 types=40000000`②面板停/启服务暴露出 K-57 并修复，复测 `GET /` 200 / 132823 B、`/ws/chat` 101③定位「自身免密登记失败: null」为 `NetworkOnMainThreadException`（K-58），改后台线程后 App 自身 did `GET /` 200、伪造 did 403 / 34 B④WebView 先弹系统浏览器（K-59），入口改 `127.0.0.1` 后留在 App 内⑤门禁页仍与 `identity.js` 抢 did（K-60），修复后清空 `app_webview` 再造竞态，直接进工作区⑥Node 24 全局 `WebSocket`（显式带 `Origin`，否则握手 `sameOrigin` 判 403）跑 `.toolchain/ws-guest.mjs`：`open/welcome/ready/presence` 后收到 `id=1` 回显，WebView 端同屏可见⑦`download_kv` 落 1 条 `kind=zip count=2 total=372`，下载记录页刷新仍在⑧拍 6 张图并按 §9 脱敏归档到 `docs/images/android-{panel-light,files,chat,downloads,gate,notification}.png`；`ui_night_mode` 切换确认原生面板固定浅色（`Theme.Material.Light.NoActionBar`），不产出深色面板 | `adb shell dumpsys activity services com.iserwa.canyou` → `isForeground=true`；`Invoke-WebRequest` 带 `X-Device-ID: d1924e35144ea32294b9bd1306` → `200 / 132823`；伪造 did（有密码时）→ `403 / 34`；`.toolchain/ws-guest.mjs` → `recv: {"type":"welcome"…}`、`recv: …"message"…"id":1…`；`sqlite3` 读设备 `chat.db`（`adb exec-out run-as … base64` 取回）→ `allowed_devices` 3 行、`download_kv` 1 条；6 张截图 82 905 ~ 213 451 B | 息屏 10 分钟、划卡存活、系统授权弹窗、真实 Wi-Fi/热点切换、软键盘遮挡、iOS Safari 与厂商浏览器仍需真机（`A4-4` 保持 `blocked`）；`A5-2` 仍待推 tag；坑位 K-56/K-57/K-58/K-59/K-60

- **2026-12-01 | A1-1 + A1-2 + A5-1 + A5-3（安卓构建链路打通） | ①用本机 Gradle 8.7 生成 wrapper 三件套并入库（`gradlew` 在索引里 `100755`、`gradlew.bat`、`gradle-wrapper.jar`），保留仓库自带的 `gradle-wrapper.properties`；装 Android SDK（cmdline-tools + `platform-tools` + `platforms;android-34` + `build-tools;34.0.0`）②`android/settings.gradle.kts` 加可选 Maven 镜像开关（`CANYOU_*_MIRROR`，未设置时零影响）③按真构建报错把 `MainActivity` 5 处 `EditText.text =` 改成 `setText(...)`（K-54），`app/build.gradle.kts` 的 `syncWebuiAssets` 改挂 TaskProvider 修掉 release lint 缺依赖 ④新增 `scripts\check-android.ps1`（wrapper 交付物 → 找 JDK17 → 找 SDK → 真构建 → 解压 APK 按相对路径逐字节比对资产；工具链缺失打印 SKIP 且 exit 0），接进 `check-all.ps1` 作为第 5 步并重写头注释 ⑤`check-pc.ps1` 显式清除 `CANYOU_GATE_PREVIEW`/`CANYOU_BANDWIDTH_PREVIEW`/`CANYOU_UI_BROWSER`（残留值会让 `TestGateBrowserPreview` 真起服务、撞 `go test` 10 分钟超时）⑥`android.yml` 改用 `./gradlew` 并去掉固定 `gradle-version`（wrapper 已入库）⑦`android_version.ps1` 头注释按实测改成 `label 1.0.1.0` ⑧全量门禁首跑暴露两处真问题：替身缺 `setText(CharSequence)` 重载（K-54，`check-contract` 的 7 个 Kotlin 对拍编译失败）、`check-all` 的落日志方式在失败分支失效并联带停掉后续步骤（K-55），均已修 | `scripts\check-android.ps1 -Release` → `wrapper 交付物齐全`、`BUILD SUCCESSFUL`、`产物 app-debug.apk: 6.28 MB`、`前端资产比对：20 个，不一致 0 个`、`产物 app-release-unsigned.apk: 5.25 MB`、`Android 构建检查通过`、exit=0；CI 重放 → `aapt2 dump badging` 得 `versionCode='1000001' versionName='1.0.1.0'`；带临时 keystore 重构建 → `app-release.apk` 5 507 291 字节、`apksigner verify --print-certs` exit=0；修完 K-54/K-55 后全量门禁 `scripts\check-all.ps1` → `== 全部离线验证通过：6 步，总 992.9 秒 ==`、exit=0（check-pc 291.1s / check-contract 615.5s / check-version 2.1s / check-kotlin 43.5s / check-android 13.2s〔`BUILD SUCCESSFUL` + `前端资产比对：20 个，不一致 0 个`〕/ phase0-probe 27.4s），各步日志均已非空 | `A5-2` 仍需推 tag 才能证明出包；`A4-4`/`A6-3` 仍需真机；坑位 K-53（GitHub / Maven Central 不可用）、K-54（替身能力边界）、K-55（check-all 日志失利）

- **2026-12-01 | 验证入口 + K-21 复修 | ①新增 `scripts/check-all.ps1`：一条命令依次跑 `check-pc` → `check-contract` → `check-version` → `check-kotlin` → `tools\probe\run.ps1`，每步输出落 `tools\probe\out\check-all\*.log`，失败时打日志尾部并汇总 exit 1；`-SkipContract`/`-SkipProbe` 可跳过长项 ②首跑发现 `phase0-probe` 1 项失败：`互通 超读上限发 1009（本实现客户端 → gorilla 服务端）` 只看到 `readerr`（K-21 的 RST 吞 1009）；按 K-21 拆断言：方向二改用新动词 `expect-close-or-readerr:1009`（看到 1009 或 RST 都算过），「本实现必须发 1009」由方向一与非法帧矩阵断言 | `check-all.ps1` 首跑：前 4 步全过（总 972.8 秒）；修完 K-21 后 `tools\probe\run.ps1` 连跑两次均 `WS 比对: 102 项通过 / 0 项不一致`、`PHASE 0: 已接入探针全部通过`、exit=0 | check-all 全量复跑作为收尾门禁；`assembleRelease`/真机项仍 blocked

- **2026-12-01 | A6-1 + A6-2 + A5-1..A5-3 + A4-5 | ①`README.md`/`README.en.md` 同步新增安卓小节（内核、前端共享、前台服务、权限、构建、tag、产物名、签名变量）+ 系统要求/技术栈/项目结构三处对齐 ②`docs/android/DIFFERENCES.md` 7 节差异清单（含「明确不允许的差异」）③`scripts/android_version.ps1`（复用 PC 归一正则，输出 `android/version.properties` 的 `versionName`/`versionCode`/`releaseVersion`；引入 `releaseVersion` 是因为 PC 的 `VERFILE` 写的是带 `v` 前缀的原值）④`scripts/check-version.ps1`（临时镜像里跑 PC `stamp_version.ps1` 与安卓脚本对拍）⑤`app/build.gradle.kts` 读 `version.properties` 注入版本 + 四变量齐全才注册 release 签名，`android/.gitignore` 忽略密钥与版本文件 ⑥`.github/workflows/android.yml`（`v*-android` 触发；`contract` job 跑 `check-pc`+`check-contract` 才构建；`build-release` 产 `dist/Canyou-android-<releaseVersion>.apk`）⑦`scripts/check-pc.ps1`（PC 回归 + `go-pc` 零差异守卫）⑧`AGENTS.md` 文档索引与「一条命令跑完全部验证」 | `check-version.ps1` → `版本对拍通过：11 个样本`（exit=0，versionCode 单调 1000001..2000000）；`check-pc.ps1` 全绿且 `git diff go-pc` 为空；`go build ./...`/`go vet ./...` exit=0 | `assembleRelease`/`android.yml` 首次触发仍待 SDK 与 CI（A5-1/A5-2 记 `in-progress`）；坑位 K-50（tag 重叠）、K-51（PS 读 UTF-8）

- **2026-12-01 | A4-3 | 浏览器矩阵：先以 headless Edge 158 跑通全量响应式验收，再换 headless Chrome 158 复跑（同一份 CDP 脚本、同一渲染树）；服务端用 `CANYOU_GATE_PREVIEW=1` 起的 18082 隔离预览（临时库、密码固定 1234、临时文件目录） | Edge：`CANYOU_UI_BROWSER=1 go test ./tests/integration -run TestResponsiveBrowser -v` → `--- PASS: TestResponsiveBrowser (52.67s)`；Chrome（`Chrome/158.0.8127.89`）：同命令 → `--- PASS: TestResponsiveBrowser (52.29s)`。日志断言：尺寸/目录/刷新迁移/选择/媒体播放释放/上传反馈/键盘/双设备同步及重连全过；主题三选项/系统变化/持久化恢复/失败回退；平级导航/关闭与 Escape/旧状态迁移/窄屏高度；未读及断线不跳页。截图存 `dist/screenshots`（Edge 与 Chrome 各一轮，后一轮覆盖前一轮） | Safari 与 iOS 侧需真机（归 A4-4）；软键盘与真机手势仍需真机验收。操作口径：`Start-Process` 起的浏览器会随沙箱命令结束被杀，必须用后台命令直接拉 `chrome.exe`，profile 放 `tools\probe\out\`（TEMP 下无写权限）

- **2026-12-01 | A4-1 + A4-2 | 把「PC 行为」固化成仓库内可校验的事实标准：①`scripts/record-contract.ps1` 把 9 个探针的输出录到 `contract/<case>/{cases,oracle}.txt`（webui 连 26 份 HTML 一起入库，zip 只入条目清单、参考 zip 用 sha256 记账，`manifest.json` 记字节数/摘要/Go 版本/基准提交）；显式排除 netinfo（机器相关，K-46）、sql（oracle 是真 SQLite 不是 Go）、server/app（无跨语言 I/O）②`scripts/check-contract.ps1` 两段：漂移守卫（重录到临时目录逐字节比 + 参考 zip 摘要）+ 双端对拍（8 个契约对拍后把 Kotlin 产物与 oracle 逐行比，再跑 4 个回归脚本）③`contract/README.md` 说明用例集、不收录原因与权威性 | `check-contract.ps1 -FixturesOnly` → `漂移检查通过：43 个文件逐字节一致，参考 zip 摘要一致`（同一脚本重录两次结果相同，证明夹具确定性）；`check-contract.ps1 -ParityOnly` → 8 个契约逐个 `Kotlin 与契约一致`、4 个回归脚本 `通过`、末行 `== 契约回归通过 ==`；`check-pc.ps1` 全绿 | 无。下一步 A4-3

- **2026-12-01 | A3-1..A3-6 | ①`app/ShareServer.kt` 按 Go 顺序装配（`gate.wrap` → `/ws/chat`、`/favicon.ico` → upload → downloads → zip → list → 目录页 → 单文件），`ServerController` 启停/热更新/落盘（`start` 成功后 `configStore.save`，运行中改密码后重新 `enroll`）②`ShareService`（`specialUse` 前台服务、`stopWithTask=false`、`START_STICKY`、通知每 3 秒刷新地址与在途数；`DownloadRecorder.activeTotal()`）③`MainActivity` 控制面板（字段与 PC 一一对应、`Texts` 与 `internal/desktop/text.go` 同字、端口变更即重启、目录选择走 SAF）④`WorkspaceActivity` 八条桥接（domStorage、不 force-dark、`onShowFileChooser`、`DownloadManager` + `X-Device-ID`、`PreviewRouting` 交 Custom Tabs、返回键先关面板、`did` 预置与 `onPageFinished` 自愈、固定 `127.0.0.1`）⑤`SelfIdentity` + `SelfEnroll`（`/gate/unlock` 登记自身）⑥`StorageAccess.realPathForTreeUri`（primary/SD/`document` 形态、拒绝 `..` 与坏转义）⑦`AndroidManifest` 权限分档 + `check-app.ps1`（服务端到端 + 纯逻辑 + 产物接线 22 条）** | `check-server.ps1` 46 项冒烟全绿；`check-app.ps1` 全绿（含 28 条文案同字、12 例 SAF、4 档权限）；`check-kotlin.ps1` 通过；`go build ./...`/`go vet ./...` 退出码 0 | 真机行为（息屏存活、系统授权弹窗、视觉布局）归 A4-4；`assembleDebug` 仍待 SDK（A1-1）

- **2026-12-01 | A2-16 | ①`api/WebAssets.kt`（`WebAssets` 接口 + `DirectoryAssets`（桌面探针直接读源码目录）+ `MapAssets`；`WebAssetLists` 的 `STYLES`/`SCRIPTS` 白名单与顺序照 `render.go` 顶部两张表，`theme-bootstrap.js` 与 `theme.css` 必须最先）②`api/MiniTemplate.kt`（`{{define}}`/`{{template}}`/`{{if .字段}}`/`{{.字段}}`/`{{style}}`/`{{script}}` 的极小子集，遇到不认识的动作**报错**而不是跳过；`htmlEscape` 与 `htmlEscapeText` 两张转义表分开）③`api/IndexRenderer.kt`（`FilesData`、`renderFiles`、`renderGate` + `displayVersion`/`safeInternalTarget`/`jsonString`）④对拍链路 `tools/probe/gowebui`（真 `webui.RenderFiles`/`RenderGate`，26 例，写 HTML 产物并报告 `len` + `sha256`）、`tools/probe/kotlin-webuicheck`、`scripts/check-webui.ps1`（报告逐行 + 产物逐字节）** | `powershell -ExecutionPolicy Bypass -File scripts\check-webui.ps1` → `对拍通过：52 行完全一致、26 个 HTML 逐字节相同`，exit=0。首轮暴露 24 字节差异并定位到 `htmlEscape` 多转了 `=` 与反引号（K-48），改完即通过。回归：12 个脚本全绿，`go build ./...`/`go vet ./...` 退出码 0 | 无。坑位 K-48、K-49；Phase 2 收官，下一步 Phase 3 的 `A3-1`

- **2026-12-01 | A2-15 | ①`net/NetInfo.kt`（`LanAddress`/`AdapterFacts`/`NetInfo(enumerate, activeNames)`：`scanLANIPv4`/`preferredIndex`/`isActiveInterface`/`lanIPv4AddressesOf`/`isVirtualAdapterName`/`isAndroidExcludedName`/`rankOf`/`parseIpv4`/`systemAdapters`；`ANDROID_EXCLUDES` 与 `LAN_PREFIXES` 照 PLAN §6.2，另保留 PC 的 10 个虚拟网卡关键字）②对拍链路 `tools/probe/gonetinfo`（只对拍 `netinfo.PreferredIPIndex`）+ `tools/probe/kotlin-netinfocheck`（另跑 8 项合成网卡自检）+ `scripts/check-netinfo.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-netinfo.ps1` → `对拍通过：24 行完全一致`、`selfcheck ok: 8 项`，exit=0。自检抓出两个真 bug：链路本地判定写成 `0xA9FEA9FE..0xA9FEFFFF`（漏掉 169.254.0.0–169.254.169.253）、同 rank 排序断言写错（末位应是 `eth9`），均已修正 | 无。坑位 K-46（Go 友好名 vs JVM 设备名）；下一步 A2-16

- **2026-12-01 | A2-14 | ①`config/AppConfig.kt`（`BandwidthLimits` 四项默认 10 MB/s、0 不限、任一项失败一起清零；`AppConfigJson` 迷你解码器照 `json.Unmarshal` 的 `checkValid` 先行；`AppConfigStore` 的 `load`/`save`/`validate`，路径落在 App 私有目录）②对拍链路 `tools/probe/goconfig`（真 `config.LoadAppConfig`/`Save`，`-dbhome` 隔离目录）+ `tools/probe/kotlin-configcheck` + `scripts/check-config.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-config.ps1` → `对拍通过：140 行完全一致`，exit=0。覆盖新装（`zip_mode` 空串）、损坏 JSON（归一 `store`）、`zip_mode` 三种非法值、负值 / 越界 / `null` 限速、密码明暗文并存、`Save` 的 `MarshalIndent` 字节形状。三处按实测定稿的语义差异：文件缺失提前返回（K-47）、`readInteger` 取负号、`fill` 检尾随内容 | 无。坑位 K-47、K-49；下一步 A2-15

- **2026-12-01 | A2-13 | ①`chat/ChatEvents.kt`（`ChatEvent` 字段与顺序照 `chatEvent`：`type,action,time,devices,clientId,no,color,name,ip,message,messages,ids,limit,oldestId,unread,visibleLimit,lastRead,error,requestId`，`type`/`color` 无 omitempty，输出复用 `GoJsonWriter`）②`chat/ChatInput.kt`（`chatInput` 的迷你解码器，沿用 K-40 口径：键名大小写不敏感、`null` 保持零值、尾随内容非法、int 拒绝小数/指数/溢出、代理对合并）③`chat/ChatRoom.kt`（单线程命令队列 + 每连接读写两条 pump、64 连接上限、send 队列 64 满回 1013、welcome→history 100 条/帧→ready→25s ping、读超时 65s、16 KiB 上限、关房间 4001、UTF-8 字节序排设备）④`chat/ChatManager.kt`（`serveWebSocket` 全序：no-store→405→403→随机 12 字节 id→合法 `?id=`→门禁权威名→`?name=`→IP 兜底→`DeviceMeta`→握手校验（connection→upgrade→method→version→origin→key，拒绝分支补 `Sec-Websocket-Version: 13`）→裸写 101→交给 `WsConn`）⑤`ws/WsConn.kt` 补 `closeSent`/`ErrCloseSent`（K-42）⑥`store/Messages.kt` + `store/SqliteMessageStore.kt`（`MessageStore` 抽象；`chat_state`/`chat_hidden` 两表按需补建，不占 `user_version`；读历史按 did 回填 no/color；id 单调；保留默认 1000）⑦对拍链路 `tools/probe/gochat`（真 `chat.Manager` + `httptest` 真监听 + 手写帧客户端）、`tools/probe/kotlin-chatcheck`（客户端是另一份独立手写帧实现，避免自己验自己）、`scripts/check-chat.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-chat.ps1` → `对拍通过：346 行完全一致`，exit=0。覆盖：未开启 403、8 种握手拒绝（POST/PUT/缺 upgrade/版本 8/跨源/缺 key/版本对但缺 key）、welcome→history→ready→presence、message/坏 JSON/大小写键/全空白、rename/color 广播与写回门禁、hide/delete/read/visible/retention、requestId 过长、201 条 ids、未知 type、顶层数组、随机 id 连接、关闭回声与 left 广播、重连权威名覆盖 URL name、未掩码帧 1002、超 16 KiB 帧 1009、disable 后 403。回归：`check-kotlin.ps1` 通过，`check-gate.ps1` 348、`check-sql.ps1` 74、`check-downloads.ps1` 328、`check-list.ps1` 134、`check-zipdl.ps1` 290、`check-upload.ps1` 208、`check-zip.ps1` 全部完全一致，`go build ./...`/`go vet ./...` 退出码 0 | 无。坑位 K-42（关闭帧只能一次）、K-43（握手 0/0 与历史 -1）、K-44（id 单调 + 保留 1000）、K-45（`read` 不回执 / `retention` 回 `settings`）；路由装配留待 A3-1；下一步 A2-14

- **2026-12-01 | A2-11 + A2-12 | ①`app/DeviceRules.kt`（`ValidName`/`ValidID`/`ValidTheme`/`RandomAvatarColor`/`SanitizeName`/`stripIPTails`/`WithIPTail`/`PeerIP` 逐函数移植；`unicode.IsDigit` 用 `Character.isDigit`、尾段长度按 UTF-8 字节、`TrimSpace` 按 Unicode White_Space）②`store/Devices.kt`（`DeviceRecord` + `DeviceRepository` 接口：allowedIds/register/info/setTheme/upsertName/upsertColor/delete，与 K-36 同一条抽象路子，探针用内存实现）③`store/SqliteDeviceStore.kt`（照 `git show 9b79629^:internal/storage/devices.go` 的 7 条语句；`changed()` 用 `SELECT changes()` 兑现 `RowsAffected`）④`store/MemoryDeviceStore.kt`（TreeMap + 自增 id）⑤`api/GateApi.kt`（`wrap`：`/gate/` 前缀永远可达、未设密码与 `/favicon.ico` 直通、已授权放行、整页 GET 改投密码页、其余 403；`serveApi` 的 405/400/403/500/404 与文案、SHA-256 hex + `MessageDigest.isEqual`、`check` 只读、`theme` 不补建、`syncAllowed` 读失败清缓存；`GateScan` 迷你 JSON 解码器；`gateJson` 键按字典序）⑥`net/HttpRequest.queryValues`（`r.URL.Query()[name]`，顺带把 `queryParam` 改成取第一个、无 `=` 值为空串、含 `;` 整对跳过）⑦`api/GoTime.nowRfc3339`；`store/LocalStore` 暴露 `devices` ⑧对拍链路 `tools/probe/gogate`（真实 `gate.Wrap` + bbolt + `httptest.Recorder`，`RemoteAddr` 可控）+ `tools/probe/kotlin-gatecheck` + `scripts/check-gate.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-gate.ps1` → `对拍通过：348 行完全一致`，exit=0。覆盖：规则 45 例（见状态看板 A2-12）与 HTTP 51 例：设密码/清密码两种状态；`/`+`Accept: text/html` 出密码页、`/chat/status` 403 文案、`/favicon.ico` 直通、未授权 header/query did 403；`check` 未登记回 `allowed:false`+`requiresPassword`、非法 did 400、GET 405、坏 JSON 400、顶层 `null`→400 设备标识无效；`unlock` 密码错 403 且不落库、正确密码登记并拼 `-1`、重复解锁保留首名；已授权后导航直达、多值 `?did=` 取末位、header 非法回落 query；`theme` 已授权 200、非法选项 400、未授权 403、无密码时未登记 403、落库后 200。设备快照逐 did 比 `id`/`name`/`theme`（`authorized_at` 归一化为 TS、随机色只比 0..7）。回归：`check-kotlin.ps1` 通过、`check-downloads.ps1` 328、`check-list.ps1` 134、`check-zipdl.ps1` 290、`check-upload.ps1` 208、`check-sql.ps1` 74 全部完全一致，`go build ./...`/`go vet ./...` 退出码 0 | 无。坑位 K-39（Kotlin 块注释嵌套）、K-40（`encoding/json` 解码口径）、K-41（门禁对拍的归一化）；下一步 A2-13

- **2026-12-01 | A2-10 | ①`store/SqlSession.kt`（`SqlSession` 接口 + `AndroidSqlSession` + `openSqlite`：单连接、`busy_timeout=3000`、事务包 `beginTransaction/setTransactionSuccessful/endTransaction`）②`store/SqliteSchema.kt`（照 `git show 9b79629^:internal/storage/{sqlite,messages,devices}.go`：`messages`/`settings` 建表与 `user_version=1` 闸门、`retention` 1..10000 校验与裁剪、`allowed_devices` 的 `pragma_table_info` 逐列迁移（重建 id 主键 → `color` → `theme`）、新增 `download_kv`/`download_seq`（`WITHOUT ROWID`，十六进制键保证 `ORDER BY key` 等于 bbolt 字节序，值 Base64））③`store/SqliteDownloadDb.kt`（`DownloadDb`/`DownloadBucket` 的 SQLite 实现，Sequence 用 `UPDATE value=value+1` 后读回，不做缓存）④`store/LocalStore.kt`（开库→迁移→暴露 `downloads`，Phase 3 的服务持这一个实例）+ `store/StoreSchema.kt` 精简为只剩库文件名 ⑤离线编译替身 `tools/probe/kotlin-stub/android/{database/Cursor,database/sqlite/SQLiteDatabase}.kt`（签名照 API 34，方法体抛异常）⑥对拍链路 `tools/probe/kotlin-sqlcheck/SqlCheck.kt`（录制会话 + 内存表模型，5 次查询钩子里独立判断版本/保留条数）+ `tools/probe/pysql/sqlcheck.py`（真库复放）+ `scripts/check-sql.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-sql.ps1` → `python 复放完成：8 个场景，82 次查询与录制结果一致`、`对拍通过：74 行完全一致`，exit=0。覆盖：全新库（5 张表的列/类型/NOT NULL/默认值/主键/WITHOUT ROWID 全部与真库一致）、旧版 `did` 作主键的门禁表迁移（`did-a`/`did-b` 行保留、id 重排 1/2、`color=-1`、`theme=system`）、中间态补列（存量行同样拿到默认值）、`user_version=2` 报「数据库版本较新，请使用新版 Canyou」且库不动（V 仍为 2）、`retention=0` 报「聊天记录保留设置损坏」且一条不删（事务回滚）、5 条消息按 `retention=2` 裁成 id 4/5、二次打开幂等、下载记录 14 步（start/finish/preview 合并/aborted/retention/load/delete/append/clear）与 `MemoryDownloadDb` 逐步一致。回归：`check-kotlin.ps1` 通过、`check-downloads.ps1` `328 行完全一致`、`check-list.ps1` `134 行完全一致`、`check-zipdl.ps1` `290 行完全一致`、`check-upload.ps1` `208 行完全一致`、`go build ./...`/`go vet ./...` 退出码 0 | 无。坑位 K-38（Android API 替身 + 真库复放）；下一步 A2-11

- **2026-12-01 | A2-9 | ①`store/Downloads.kt`（`DownloadRecord`/`DownloadFileEntry`、`DownloadBucket`/`DownloadDb` 接口、`DownloadStore` 逐行移植 `storage/downloads.go`：`start`/`finish`/`append`/`load`/`setRetention`/`retention`/`clear`/`delete`/`markStaleRunning` + `recentPreview` 8 条回扫 + 5 分钟合并窗口 + 保留条数裁剪 + 定长编码）②`store/MemoryDownloadDb.kt`（`TreeMap` + 字节序比较器，探针专用）③`api/DownloadRecorder.kt`（`didOf` 取值、`capFiles` 500、发号与 active 登记、`CountingStream` 只数不下发、`complete` 幂等 + `declaredLength` 覆盖 total + `aborted`）④`api/DownloadsApi.kt`（405→400 无 did→`clear`/`delete`/`retention`→200；迷你 JSON 解码器；`map[string]any` 键序 `active`<`ok`<`records`<`retention`）⑤`api/HttpError.kt`（共享 `http.Error`）与 `api/FileTracking.kt`（`fileKind`/`fileDisplayName`/`statFile`，对应 `share/handler.go` 三处）⑥接入：`api/Transfers.kt` 的 `complete` 扩成 `(request, declaredLength, aborted)`、`net/HttpRequest` 加 `aborted`、`net/HttpServer` 在 `IOException` 时置位、`share/FileServer` 的写实体点统一走 `transfer?.wrap(...)`（`ZipApi` 改用共享 `httpError` 并回传声明长度）⑦对拍链路 `tools/probe/godownloads`（真实 `DownloadRecorder` + 真实 bbolt + `httptest.NewServer`）、`tools/probe/kotlin-downloadscheck`、`scripts/check-downloads.ps1`** | `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-downloads.ps1` → `对拍通过：328 行完全一致`（89 例步骤 × 3~9 行），exit=0；附 Kotlin 自检 `[selfcheck] 保留条数损坏：读取报错「下载保留条数设置损坏」`（Go 侧没有公开接口能写坏这个键）。覆盖：单文件 5B/zip 声明 0→写时捕获 1234/zip 未声明 321（total 保持 0）/preview 同文件 5 分钟内合并成一条/同名不同文件不合并/aborted 不合并也不改历史/无 did 与非法 did 不记账、头非法回落 `?did=`/非法 kind 落库失败但句柄仍有效/保留条数 2 立即裁剪/append 恰好 5 分钟仍合并与 5 分 1 秒不合并/8 条后不再回扫/参数校验（非法 kind、空 did、非法 id、越界保留条数）/删除跳过 running 与忽略非法 id/清空连同 running/`MarkStaleRunning` 跨设备改 aborted/HTTP：GET 405、无 did 400、非法 did 400、空体、未知 action、`?did=` 删除、`ids` 含字符串、retention 2/-1/1.5、clear、clear 带未知嵌套键、70 KB 实体截断。回归：`check-kotlin.ps1` 通过、`check-zipdl.ps1` `290 行完全一致`、`go build ./...`/`go vet ./...` 退出码 0 | 无。坑位 K-36（存储层抽象，A2-10 接 SQLite）、K-37（时间戳归一化）、K-28 补第三条（探针 stderr）；顺手把 `tools/probe/out/oldsqlite.go` 改名为 `.go.txt`（`tools/probe/out` 虽被 gitignore，但 `go build ./...` 会把里面的 `.go` 当包编译，缺 `modernc.org/sqlite` 直接失败）。下一步 A2-10

- **2026-12-01 | A2-8 | ①`api/UploadApi.kt`（405→400 未配置→413 声明超限→500 建目录→413 解析→400 无 file 分片→200；`BodyLimit` 等价 `MaxBytesReader`、限速走 `BandwidthManager.open`、`uniqueFilePath` 的 `(N)` 递增、`GoJsonWriter` 输出 ok/message/saved/failed）②支撑改动：`net/HttpResponse` 加 2048 小实体缓冲与 `flush()`（K-33）、`net/HttpServer` 加 `remoteAddr`/`tooMuchUnread`（提升为模块内可见，探针复用）/有界排空、`net/HttpStreams` 加 `remaining()`/`drain(limit)`、`share/PathUtil.fileBase` 重写（K-35）、`api/ByteOrder.kt` 抽出 UTF-8 字节序比较 ③对拍链路 `tools/probe/goupload`（真实 `share.NewHandler` + 真实 multipart 解析 + 真实 `os.Create` 落盘 + `httptest.NewServer`，裸 socket 造声明 2 GB+1）、`tools/probe/kotlin-uploadcheck`、`scripts/check-upload.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-upload.ps1` → `对拍通过：208 行完全一致`（26 例 × 8 行），exit=0；附 `[selfcheck] 解析中途越限：413 + Connection: close，无残留`。覆盖：405 / 未配置 / 声明 2 GB+1（连 `Connection: close` 一起比）/ 非 multipart / 无 boundary / 截断 / 无 file 字段 / 单文件 / 落盘重名 `a(2).txt` / 双文件 / 同请求重名 `same(1).txt` / `.` / `..` / `/` / `\` / `filename=""` / 路径穿越 / `C:\dir\y.txt` / `.bashrc`→`(1).bashrc` / `a.`→`a(2).` / `a.tar.gz`→`a.tar(1).gz` / 中文件名 / emoji 字节序 / 空文件 / `filename*=UTF-8''` / 5 文件。回归：`check-kotlin.ps1` 通过、`check-list.ps1` `134 行完全一致`、`check-zipdl.ps1` `290 行完全一致`、`check-zip.ps1` store 逐字节一致 | 无。坑位 K-33/K-34/K-35；下一步 A2-9

- **2026-12-01 | A2-7 | ①`api/ZipApi.kt`（405→400 表单→400 base→逐目标 400/404→400 空选；UTF-8 字节序收集、跳过 symlink、store 长度预估与降级 deflate、`Content-Disposition` 与 `Content-Length`、`http.Error` 语义的错误体）②`api/GoTime.kt`（`time.RFC3339Nano`：9 位小数去尾零、零偏移写 `Z`）③`api/Transfers.kt` 补 `TransferTracker`/`Transfer` 抽象与 `deviceIdOf`（`X-Device-ID` 优先、`?did=` 取最后一个有效值）、`net/Form.kt` 抽出可返回 null 的 `queryUnescape` ④对拍链路 `tools/probe/gozipdl`（真实 `share.NewHandler` + 真实 `DownloadRecorder` + bbolt 落库 + `httptest.NewServer` 真连接，`-out` 直写 UTF-8）、`tools/probe/kotlin-zipdlcheck`（自解中央目录回读、注入 Windows 权限位、本地 ProbeTracker）、`scripts/check-zipdl.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-zipdl.ps1` → `对拍通过：290 行完全一致`（30 例 × 8~9 行），exit=0。覆盖：单文件/单目录/多目标/逗号分隔/空白片/尾斜杠/`base` 子目录/`base` 嵌套/`base=/`/空目录（22 字节空包）/字节序/根混合 10 条目/缺失 404/越界与等于 base 400/父级 400/`..` 收敛 200/`../../etc/passwd` 404/`;` 400/`%zz` 400/纯查询串 200/`?did=` 与 `X-Device-ID` 记账/无 did 与非法 did 不记账/deflate×2；store 用例 `body-sha256` 与 Go 逐字节相同（等价于证明条目名、mtime extra、DOS 时间、权限位、`Content-Length` 全对齐），下载记录 kind/name/count/total/status/files 逐字段对齐（Go 侧读的是 bbolt 落库结果）。回归：`check-kotlin.ps1` 通过、`check-list.ps1` `134 行完全一致`、`check-zip.ps1` 1286808 字节逐字节一致 | 无。坑位 K-29/K-30/K-31/K-32；下一步 A2-8

- **2026-12-01 | A2-6 | ①`api/GoJson.kt`（Go `encoding/json` 的 writer：字段顺序、`\u003c/\u003e/\u0026`、U+2028/29、控制字符、孤立代理→`\ufffd`、`Encoder` 末尾补换行）②`api/ListApi.kt`（`serve` 与可离屏对拍的 `respond(method, body)`、只取 `path` 的迷你 JSON 解析器、目录优先/时间倒序/名称升序、`%.1f` 银行家舍入、错误响应 `items:null`）③`share/PathUtil` 补 `dir`/`join` ④对拍链路 `tools/probe/golist`（造确定性夹具 + 真实 `share.NewHandler`）、`tools/probe/kotlin-listcheck`、`scripts/check-list.ps1`** | `powershell -ExecutionPolicy Bypass -File scripts\check-list.ps1` → `对拍通过：134 行完全一致`（24 例请求 × 5 行 + 7 例转义），exit=0。覆盖：200/404/400/405、`../../` 收敛到根、`/sub/../sub`、文件当目录、盘符与 NUL、空体/截断/数组/数字/布尔/`null`/重复键/转义斜杠/尾随垃圾、空目录 `items:[]`、CJK+emoji+`&`+U+2028、1280 B→`1.2 KB`（半偶舍入） | 无。坑位 K-27（`raw(Char)` 截断）与 K-28（探针环境）。下一步 A2-7

- **2026-12-01 | A2-2..A2-5 + 工具链解锁 | ①`net/MultipartStream.kt`（边扫边界边落盘，超 32 MiB 转临时文件）②`share/{PathUtil,FileServer}.kt` + `net/HttpProto.kt` 的 Range/前置条件/MIME（静态文件服务照 `fs.go` 判定顺序）③`bandwidth/{RateLimiter,TokenBucket}.kt`（双层令牌桶、generation 防热更新、空闲清扫）④`zip/ZipStreamWriter.kt`（store/deflate、补零、zip64 边界拒绝）⑤发现 IntelliJ 自带 kotlinc，补 `scripts/check-kotlin.ps1` 与 `scripts/check-zip.ps1`，并在一次全量编译中修掉两个真实错误（`StoreSchema.kt` 块注释嵌套、`HttpProto` 两处 `String?` 推断）** | `powershell -ExecutionPolicy Bypass -File scripts\check-kotlin.ps1` → `Kotlin 编译检查通过`（exit=0，kotlinc 2.0.21 / JDK 17）；`powershell -ExecutionPolicy Bypass -File scripts\check-zip.ps1` → `长度预估: kotlin=1286808 go=1286808`、`store 产物与 Go 逐字节一致`、`补零分支: 长度 1286808`、`deflate 回读: 8/8`、`store 回读: 8/8`，exit=0 | 无。坑位见 K-24/K-25/K-26；`assembleDebug` 仍待 Gradle/SDK（K-8）

- **2026-12-01 | A2-1 | 落地 Kotlin HTTP 层 `net/{HttpServer,HttpRequest,HttpResponse,HttpParser,HttpStreams,HttpProto}.kt`：逐条转写已通过 A0-2 的 `HttpLite.java`（accept 循环、请求行/头部上限 64 KiB·100 行、chunked 与 Content-Length 解码、成帧三态、`Counting` 长度对账、keep-alive、hijack 清 soTimeout、abortAfter 走 RST、裸 400 断连收尾），并按 K-13 把 `queryParam` 改成取第一个值** | **未能验证**：本机无 Gradle/kotlinc（K-8），只做了逐行对读；转写中修掉一处 Java 侧隐患：查询串解码改为 `strictDecode`（`%` 后不是两位十六进制时整对丢弃，与 Go `ParseQuery` 一致） | 已由后续提交的 `scripts/check-kotlin.ps1` 补上编译验证（通过）；A0-2 报文回归仍待能起服务 | 2026-12-01 |

- **2026-12-01 | A1-1..A1-4 | 落地 `android/` Gradle 工程骨架（AGP 8.5.2 + Gradle 8.7 + Kotlin 1.9.24、版本目录 `gradle/libs.versions.toml`）、`app` 模块（manifest / res / proguard / 本地化 .gitignore）、`syncWebuiAssets` 同步任务、六层包 `app/api/net/ws/zip/store`、ZXing `core` 依赖** | **未能验证构建**：`gradle`/`kotlinc`/`adb`/`sdkmanager` 均不存在，`ANDROID_HOME` 为空，`~/.gradle/wrapper/dists` 里只有两个未完成的 `.part`（K-8 补充）；已核对：骨架文件均已写入，源目录 `internal/webui` 零改动 | `A1-1` 记 `blocked`；`A1-2`/`A1-3`/`A1-4` 记 `in-progress`。装好 SDK 后按「当前焦点」的解锁步骤一次跑通（含 `gradle wrapper` 生成 `gradle-wrapper.jar`）

- **2026-12-01 | A0-3 + A0-4 | 新建 `tools/probe/wsclient`（gorilla/websocket v1.5.3 对端，`-dial`/`-serve` + 脚本 DSL）与 `tools/probe/java/WsLite.java`（照抄 gorilla 的帧校验、关闭码、握手校验）、`WsProbe.java`（编排三组用例）；结论归档到本文件 K-10..K-23** | `powershell -NoProfile -ExecutionPolicy Bypass -File tools\probe\run.ps1` → `WS 比对: 102 项通过 / 0 项不一致（9529 ms）`，`PHASE 0: 已接入探针全部通过`，`exit=0`。覆盖：8 组双向互通 + 分片间插 ping（两方向）、13 种握手变体（与 gorilla 逐报文比对；`房间未打开` 为本实现专有分支只做单边断言）、16 例非法帧矩阵（掩码/RSV/opcode/控制帧长度/FIN/孤儿 continuation/close 载荷/64 位长度/读上限） | 无。已知退路：K-21 的 1009 观察只能靠「不发载荷」绕开 RST。

- **2026-12-01 | A0-2 | 新建 `tools/probe/gohttp`（`net/http` 参照服务）与 `tools/probe/java/{HttpLite,HttpProto,MultipartStream,ProbeServer,TokenBucket,HttpProbe}`，把自写 HTTP 层与 `net/http` 逐报文对拍** | 同一条命令 → `报文比对: 54/54 用例完全一致`；`multipart 单元: 8 种切分位置结果一致`；`第三方客户端: java.net.http 完成 5/5 个请求`；限速 `60000 字节 @40000 B/s 用 544 ms`；Range/206/If-Range/If-None-Match/If-Match/HEAD/keep-alive/chunked/上传全过（超限用例两侧同为 `SocketException: Connection reset`，归为一类） | 无。结论：自写 HTTP 层可行，坑位见 K-13、K-16、K-17、K-18、K-19。

- **2026-12-01 | A0-1 | 新建 `tools/probe/gozip`（用 Go `archive/zip` 造参照产物 + 字段清单）与 `tools/probe/java/ZipProbe.java`（按 Go 帧布局自算长度并逐字节比对）** | `清单: mode=store entries=8 goStoreLen=1286808 goActual=1286808`；`长度: java=1286808 go=1286808`；`字段比对: 覆盖 286 个字段，骨架差异 0，平台元数据差异 0`；`CRC: 8 条… 逐条一致`；补零分支长度仍为 1286808；deflate 产物 1287217 字节只验可解压（K-9） | 无。结论：store 模式的 `Content-Length` 可精确预估；坑位见 K-10、K-11。

- **2026-11-30 | A-DOC | 从 `go-pc`（`bcb9279`）新建 `android` 分支，落地 `AGENTS.md`、`docs/android/PLAN.md`、`docs/android/STATUS.md`；同时实测本机工具链** | 落地前 `git status --short` 为空；`.gitignore` 未忽略 `docs/`；`go build ./...` 退出码 0（PC 代码零改动）；`git log -1 --format=%B` 落文件核验为无 BOM 的 UTF-8 | 需装 Android SDK 与 Gradle（K-8）才能进 A1-1；Phase 0 路线待用户定（当前焦点 ①）；K-6 待用户定；下一步 A0-1。

## 接手协议

1. 读仓库根 `AGENTS.md`（分支、硬约束）。
2. 读本文件「当前焦点」与「已知坑」。
3. `git log --oneline -15`，确认在 `android` 分支。
4. 跑现有验证：PC 侧 `go build ./...`；安卓侧 `./gradlew test`（骨架未建时可跳过）。
5. 把要做的任务置为 `in-progress` 再动手；收工前更新状态看板、必要时追加进度日志，同一 commit 提交代码与状态。
