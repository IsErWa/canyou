# 安卓真机验收清单（A4-4 / A6-3）

> 本文件是 `docs/android/PLAN.md` §6.5 的可执行版本：每条都有前置条件、操作、判据与取证方式。
> 执行者只需一台安卓手机 + USB 线 + 仓库内 `adb`，把「结论」列填成 `通过` / `不通过`（附现象）即可。
> 未执行前 `A4-4`（手测）与 `A6-3`（截图）在 `STATUS.md` 里保持 `blocked`。

## 0. 准备

| 项 | 要求 |
| --- | --- |
| 设备 | Android 10（API 29）及以上，建议覆盖一台 API 29 与一台 API 34+ |
| 安装 | `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`（需先完成 `A1-1` 的构建解锁） |
| 权限 | 首次启动按提示授予通知、全文件访问（`MANAGE_EXTERNAL_STORAGE`） |
| 同网段 | 另备一台电脑或第二台手机，与手机同处一个 Wi-Fi |
| 记录 | 首次执行时先在下方「设备与环境」表登记机型与系统版本，后续结论按行回填 |
| 匿名化 | 截图与日志不得出现真实 IP、主机名、账户目录、共享绝对路径、访问密码、真实文件名（`AGENTS.md` 硬约束 4 / K-5） |

## 设备与环境

| 序号 | 机型 | Android 版本 | 屏幕 | 执行人 | 日期 |
| --- | --- | --- | --- | --- | --- |
| ① | Android Emulator `canyou34`（`pixel_5`，AOSP `android-34` default x86_64，emulator 37.3.10 / WHPX） | Android 14（API 34） | 1080×2340 | Agent（自动续跑） | 2026-12-01 |
| ② | Android Emulator `canyou35`（`pixel_5`，AOSP `android-35` default x86_64，emulator 37.3.10 / WHPX） | Android 15（API 35） | 1080×2340（dpr 2.75） | Agent | 2026-12-03 |
| ③ | Samsung Galaxy S23（真机） | Android 16（API 36） | 1080×2340（dpr 3.0） | Agent | 2026-12-04 |

> ① 是模拟器，只能证明「应用逻辑 + 平台接线」，不能代替真机的休眠、厂商电源管理、真实网卡与系统授权弹窗；它跑通的子集单列在 §11。

## 1. 服务生命周期

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 1.1 | 已配置目录 | 点「启动」 | 通知栏出常驻通知，含访问地址与在途数 `0`；面板地址可复制 | `adb shell dumpsys activity services \| Select-String Canyou` |  |
| 1.2 | 服务运行中 | 电脑浏览器打开面板地址 | 正常出目录页（无密码时直接进） | 浏览器截图（脱敏） |  |
| 1.3 | 服务运行中 | 按 Home 键回桌面 | 服务不掉，通知仍在，电脑可继续访问 | 同 1.1 |  |
| 1.4 | 服务运行中 | 划掉最近任务卡片 | `stopWithTask=false`：服务仍在，电脑可继续访问 | 同 1.1 |  |
| 1.5 | 服务运行中 | 息屏，等 10 分钟 | 服务仍在；期间电脑发起一次下载应能完成 | `adb logcat -d -s ShareService` |  |
| 1.6 | 服务被系统杀掉 | 重新进入 App | 自动恢复服务（`START_STICKY`），通知与地址回来 | `adb shell dumpsys activity services` |  |

## 2. 传输、打包与限速

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 2.1 | 目录内 ≥ 500 个文件 | 手机浏览器开目录页并下拉 | 列表分页/滚动流畅，首屏 < 2 s；无横向溢出 | 录屏或截图 |  |
| 2.2 | 打包模式 = store | 勾选多个文件下载 zip | 进度条按 `Content-Length` 显示百分比，末尾一次跳到 100% | 浏览器截图 |  |
| 2.3 | 打包模式 = deflate | 同上 | 无百分比（长度未知），进度为不确定态，文件可正常解压 | 浏览器截图 |  |
| 2.4 | 单客户端下载 1 MB/s、所有客户端下载 2 MB/s | 同一台电脑并发 2 个下载 | 单连接≈1 MB/s；两个连接共享同一份「单客户端」额度，各≈0.5 MB/s（`peerKey` 只认 IP，与 PC 同源）；合计不超过 2 MB/s | 电脑侧计时（`curl -o NUL` + `%{speed_download}`） |  |
| 2.5 | 限速设为 0 | 同上 | 不限速，速率贴近链路带宽 | 同上 |  |
| 2.6 | 上传目录已设 | 电脑上传同名文件两次 | 第二次落盘为 `name(1).ext`；页面 `saved` 显示改名后的名字 | 手机文件管理器 + 页面截图 |  |
| 2.7 | — | 上传 2 GB+ 单文件 | 页面提示超限，服务不断（连接按约定关闭） | 页面截图 |  |
| 2.8 | — | 手机浏览器上传一个文件 | 走 `onShowFileChooser` 弹出系统选择器，能选中并成功落盘 | 截图 |  |

## 3. 聊天与设备

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 3.1 | 两台设备已授权 | 互发消息 | 双方即时可见，`nickname`/头像色一致 | 双机截图 |  |
| 3.2 | 有历史消息 | 删除自己发的消息；再对别人的消息点「隐藏」 | 删除：主表真删并广播，两台都看不到；隐藏：只写本机 tombstone，另一台仍可见 | 双机截图 |  |
| 3.3 | 另一台设备发消息 | 本机在文件页 | 未读角标 +1，点进聊天后清零 | 截图 |  |
| 3.4 | 聊天页打开 | 关闭 Wi-Fi 再打开 | 先提示断开，恢复后自动重连，消息不丢 | `adb logcat -d -s ChatRoom` |  |
| 3.5 | 设备页 | 修改设备名 | 名称在聊天与设备页同步；超过 32 字被截断 | 截图 |  |
| 3.6 | 设备页 | 删除一台设备 | 该设备下次访问需重新过门禁 | 截图 |  |

## 4. 下载记录

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 4.1 | — | 下载一个文件 | 记录 `running → done`，`kind=file`，字节数与实际一致 | 面板截图 |  |
| 4.2 | — | 下载 zip | `kind=zip`，`count` 与所选条目数一致 | 面板截图 |  |
| 4.3 | — | 预览图片/音频/视频 | `kind=preview`，同一文件 5 分钟内多次预览合并成 1 条 | 面板截图 |  |
| 4.4 | 有下载记录 | 中断一次下载 | 记录变 `aborted`，`ended` ≥ `started` | 面板截图 |  |
| 4.5 | 有 `running` 记录 | 尝试删除该条 | 删不掉（进行中记录不可删） | 面板截图 |  |
| 4.6 | 保留条数设为 2 | 再下载 3 次 | 只留最新 2 条 | 面板截图 |  |
| 4.7 | 有记录 | 清空 | 含 `running` 一起清掉 | 面板截图 |  |
| 4.8 | 刷新页面 | — | 记录仍在（已落 SQLite） | 面板截图 |  |

## 5. 门禁与免密

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 5.1 | 未设密码 | 设置访问密码 | App 自身不卡在密码页（`SelfEnroll` 已登记）；电脑浏览器出密码页 | 双端截图 |  |
| 5.2 | 已设密码 | 电脑输入错误密码 | 403，页面提示错误，不新增设备记录 | 截图 |  |
| 5.3 | 已设密码 | 电脑输入正确密码并填名称 | 进入目录页；设备页出现该设备 | 截图 |  |
| 5.4 | 已设密码 | 手机 WebView 打开工作区 | 直接进入（`did` 预置 + 自身已登记） | 截图 |  |
| 5.5 | 已设密码 | 清除 App 数据后重进 | 重新登记成功，仍可直接进入 | 截图 |  |
| 5.6 | — | 清空密码 | 电脑端不再要求密码 | 截图 |  |

## 6. 网络切换

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 6.1 | 服务运行中 | 从 Wi-Fi A 切到 Wi-Fi B | 通知与面板的地址、二维码在 3 秒内刷新；旧地址失效 | 截图 + `adb logcat -s ShareService` |  |
| 6.2 | 只有移动数据 | 启动服务 | 地址回落到可用网卡或提示无局域网地址（与 PC 同口径） | 截图 |  |
| 6.3 | 有热点 | 开启热点后用另一台连上 | 地址切到热点网段，另一台可访问 | 截图 |  |

## 7. 外壳与 WebView（A3 真机项）

| # | 前置 | 操作 | 判据 | 取证 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 7.1 | 首次启动 | 观察权限弹窗 | 通知（33+）、全文件访问（11+）分别按版本弹出，拒绝后有可读提示 | 截图 |  |
| 7.2 | 控制面板 | 逐字段核对 | 查看目录/上传目录/IP/端口/密码/限速四项/打包模式/启停/复制地址/浏览器打开/二维码齐全，文案与 PC 同字 | 双端截图 |  |
| 7.3 | 面板窄屏 | 竖屏手机 | 无横向滚动，控件不重叠，触控区 ≥ 44 dp | 截图 |  |
| 7.4 | 工作区 | 点「上传」 | 系统文件选择器出（桥接第 3 条） | 截图 |  |
| 7.5 | 工作区 | 新标签页预览 PDF/HTML/文本 | 交 Custom Tabs 打开（桥接第 5 条） | 截图 |  |
| 7.6 | 工作区 | 长按/点击下载链接 | 走 `DownloadManager`，通知栏可见下载（桥接第 4 条） | 截图 |  |
| 7.7 | 面板打开 | 按返回键 | 先关面板，再按才 `goBack()`（桥接第 6 条） | 录屏 |  |
| 7.8 | 深色系统主题 | 切换系统深浅色 | 页面跟随（未启用 `setForceDark`，桥接第 2 条） | 截图 |  |
| 7.9 | 刷新页面 | 连续刷新 3 次 | 设备身份 `did` 不变（桥接第 1 条 `domStorage`） | 设备页截图 |  |
| 7.10 | 输入框聚焦 | 弹出软键盘 | 布局不被遮挡过多，可滚动到输入框 | 截图 |  |

## 8. 浏览器矩阵（真机侧）

| # | 设备 | 操作 | 判据 | 结论 |
| --- | --- | --- | --- | --- |
| 8.1 | iOS Safari | 打开目录页、下载、预览图片/视频、拖动视频进度条 | 与 PC 同行为；`Range` 与 MIME 无异常 |  |
| 8.2 | Android Chrome | 同上 | 同上 |  |
| 8.3 | Android 厂商浏览器 | 同上 | 同上（不支持的预览类型应走下载兜底） |  |

> 桌面侧 Chrome 158 与 Edge 158 已由 `tests/integration/browser_test.go` 自动覆盖（见 `STATUS.md` A4-3），本表只补真机/其它内核。

## 9. 截图归档（A6-3）

| 图 | 来源 | 路径 |
| --- | --- | --- |
| 控制面板（浅色） | 第 7.2 条 | `docs/images/android-panel-light.png` |
| 工作区目录页（手机竖屏） | 第 2.1 条 | `docs/images/android-files.png` |
| 聊天（双机） | 第 3.1 条 | `docs/images/android-chat.png` |
| 下载记录 | 第 4.8 条 | `docs/images/android-downloads.png` |
| 门禁页 | 第 5.1 条 | `docs/images/android-gate.png` |
| 通知栏常驻通知 | 第 1.1 条 | `docs/images/android-notification.png` |

归档前逐张检查：不得出现真实 IP、主机名、`/storage/...` 之外的私有目录、访问密码、真实文件名；必要时用示例文件（`示例文件.txt` 之类）重拍。

> 实现口径：控制面板是原生 Android 视图，主题固定 `Theme.Material.Light.NoActionBar`（`res/values/themes.xml`），不随系统深浅色变化，所以只有浅色一版，不产出 `-dark.png`；工作区页面（WebView）跟随系统深浅色，已由 §11 的 7.8 在模拟器实测（窗口主题 `Theme.Canyou.Workspace` = `android:Theme.DeviceDefault.DayNight`，见 K-65），`A4-3` 的浏览器矩阵只覆盖桌面 Chromium。门禁页上的版本号显示 `dev`：未盖版本的调试构建与 PC 的 `var Version = "dev"` 同字。

## 10. 一键取证命令（脱敏前先本地留存）

```powershell
adb devices
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb logcat -d -s ShareService:V ChatRoom:V AndroidRuntime:E
adb shell dumpsys activity services | Select-String -Pattern Canyou
adb exec-out screencap -p > tools\probe\out\device-shot.png
```

日志里的 IP 与路径在贴进 Issue 或文档前必须替换成 `192.0.2.x` 与 `/sdcard/示例/`。

## 11. 模拟器实测记录（非真机）

环境：AVD `canyou34`（`pixel_5` / AOSP `android-34` default x86_64 / emulator 37.3.10 / WHPX / `-no-window -gpu swiftshader_indirect`），设备侧 `10.0.2.16` 是 AOSP 虚拟 NAT 段，主机侧走 `adb forward tcp:18080 tcp:8080`。2026-12-03 追加 AVD `canyou35`（同配置，AOSP `android-35` default x86_64，首次启动占用 userdata 约 7.4 GB），专门补 K-71 的 `targetSdk 35` 窗口行为；下表标注「API 35」的条目出自该机，其余出自 `canyou34`。登机命令：

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices                     # emulator-5554  device
& $adb install -r -g android\app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n com.iserwa.canyou/com.iserwa.canyou.app.MainActivity   # 再在面板上点「启动服务」
& $adb shell am start -n com.iserwa.canyou/com.iserwa.canyou.app.WorkspaceActivity -e url http://127.0.0.1:8080   # 可选：直接开工作区
```

| 条目 | 操作 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1.1 | 面板「启动服务」后 `adb shell dumpsys activity services com.iserwa.canyou` | `ShareService isForeground=true foregroundId=1 types=40000000`，通知文案含访问地址与在途数 | `android-notification.png` |
| 1.2 | 主机 `Invoke-WebRequest http://127.0.0.1:18080/`（带本机 did） | `200`，`132 823` 字节目录页 | 命令输出 |
| K-57 回归 | 停止→启动服务 | 停止后连接被断、按钮变「启动服务」；再启动后 `GET /` 仍 200、`/ws/chat` 回到 `101`，日志无 `already-closed` | 命令输出 |
| 2.2 / 4.2 / 4.8 | 下载一次 2 个示例文件的 zip 后打开下载记录页并刷新 | 记录 `kind=zip`、`count=2`、`total=372`、状态完成；刷新后仍在（落 SQLite `download_kv`） | `android-downloads.png` |
| 4.1 / 4.2（记录文案） | 下载记录页对照 4 条记录（单文件 + 3 次打包） | 单文件条 `文件下载 示例文件.txt 22 B 完成`；打包条 `打包下载 Canyou-…zip 2 个文件 · 372 B 完成`，与 `kind`/`count`/`total` 逐字段一致 | `a4-4-downloads-records.png`（过程截图，不入库） |
| 4.3（预览合并） | 目录页点开同一张 `pic.png` 预览，按返回键关掉后再点一次 | 下载记录只新增 **1** 条 `预览打开 pic.png 预览 · 70 B 完成`（5 分钟合并窗口生效），总记录 6 条 | `a4-4-preview-records.png`（过程截图，不入库） |
| 2.6 / 2.8 / 7.4（上传） | 面板「上传目录」→ SAF 选 `Download/示例`（系统弹「Allow Canyou to access files in 示例?」）→ 工作区「上传文件」→「选择文件」拉起系统选择器 → 选 `示例文件.txt` →「上传文件」 | 选择器由 `onShowFileChooser` 拉起（桥接第 3 条）；页面提示「上传成功」；服务端落盘 `Download/示例/示例文件(1).txt` 22 B（`uniqueFilePath` 的 `(1)` 递增）；事后已清理测试文件 | `a4-4-upload-{dialog,picked,done}.png`（过程截图，不入库） |
| 3.1 | 第二端 `ws://127.0.0.1:18080/ws/chat?id=<已授权 did>`（必须自带 `Origin`）发一条消息 | 收到 `welcome → history → ready → presence`，消息在 WebView 端即时显示（`id=1`） | `android-chat.png` |
| 5.1 | 有密码时用伪造 `X-Device-ID` 请求 `/` | `403`，`34` 字节密码页 | 命令输出 |
| 5.2 | 已设密码后用新 did 发错误密码 `POST /gate/unlock` | `403`，设备表不多出行（`allowed_devices` 仍 5 条） | 命令输出 |
| 5.3 | 外部浏览器输对密码并点「验证并进入」 | 直接落到目录页，设备表新增 `Android-1`（与指纹同源 did）；API 侧同形请求返回 `{"allowed":true,…,"name":"ok-device-1"}` | `allowed_devices` 导出 + 手动 |
| 5.4 | 清空 WebView 存储（`run-as rm -rf app_webview`）后重开工作区 | 不用输密码，直接落在目录页（K-60 的并发抢跑已修） | `android-files.png` |
| 5.6 | 面板清空访问密码并「保存并应用」 | `config.json` 的 `password_hash` 为空，伪造 did 也返回 `200` | 命令输出 |
| 7.2 | 面板逐字段核对 | 运行中 8080 / `Download` / 10.0.2.16 / 8080 / 密码未设置 / 四项 10 MB/s | `android-panel-light.png` |
| 7.7 | 工作区里先开面板再按返回键 | 先关面板，再按才 `goBack()` | 手动 |
| 7.9 | 连续刷新工作区 | did 恒为 `d1924e…`（`domStorage` + A3-5 预置生效） | 设备页 |
| A3-5 | 设密码后启动服务 | 自身 did 免密直达（`SelfEnroll` 已改后台线程，K-58）：带 `X-Device-ID` 的 `GET /` 为 `200 / 132 821 B` 目录页，而同一时刻无 did 的请求是 `403` | 命令输出 |
| 1.3（Home） | 服务运行中按 Home 键回桌面 | `isForeground=true`；带本机 did 的 `GET /` 仍 `200 / 132 821 B`，通知还在 | `a4-4-home.png`（过程截图，不入库） |
| 1.4（划卡） | 从最近任务里划掉卡片（`input swipe 540 900 540 80 200`） | 卡片消失后进程 pid 不变（`7186`）、`isForeground=true`、`GET /` 仍 `200` —— `stopWithTask=false` 在 AOSP 上确实是「划卡不停服务」 | `a4-4-recents-after.png`（过程截图，不入库） |
| 1.5（息屏 10 分钟） | `input keyevent 223` 息屏（`mWakefulness=Asleep`），60 s 后从主机下载一个示例文件，再等 9 分钟 | **期间下载完成**：息屏 60 s 时 `MID-DL STATUS=200 LEN=22`；10 分钟后 `isForeground=true`、`END-GET=200`（服务未被休眠回收） | `.toolchain/shots/a4-4-sleep.log`（过程日志，不入库） |
| 1.6（系统杀进程） | `adb shell kill -9 <pid>` 后回到 App | 4 秒内 `START_STICKY` 拉起新进程（`7186 → 7498`）、`isForeground=true`、`GET /` `200`，面板地址回来 | 命令输出 |
| 7.6a（打包下载落盘） | 工作区全选「示例」目录 → 点「下载」（`POST /zip` 表单） | 修复前：WebView 落不了 POST，`DownloadListener` 只拿到 URL，`DownloadManager` 用 GET 重放，`ZipApi` 回 `405 打包下载仅支持 POST`，通知栏「Download unsuccessful」（K-63）。修复后：注入脚本把 `/zip` 表单交给 `CanyouNative.postDownload`，原生 POST 流式落盘 `/sdcard/Download/Canyou-20261202-012515.zip`（372 B、2 条目、`zipfile` 校验 `BAD=None`），通知「已保存到下载目录」 | 命令输出 + 通知 |
| 7.6b（单文件链接） | 目录页点单个文件（`<a download>`） | 交 `DownloadManager`，自动带 `X-Device-ID`，通知栏可见下载（AOSP 上 `captive_portal_mode=0` 后才把网络判为 `VALIDATED`，否则任务长期 `PENDING`，见 K-64） | 通知 |
| 7.10（软键盘） | `settings put secure show_ime_with_hard_keyboard 1` 后点聊天输入框 | `dumpsys input_method` 显示 `mInputShown=true`；输入框与发送键都可见、消息区收缩，发消息成功（页面提示「消息已保存并发送」） | `a4-4-keyboard.png`（过程截图，不入库） |
| 7.1（系统授权弹窗） | ①`pm revoke com.iserwa.canyou android.permission.POST_NOTIFICATIONS` 后重开面板；②`appops set com.iserwa.canyou MANAGE_EXTERNAL_STORAGE deny` 后点「启动服务」 | ①系统弹「Allow Canyou to send you notifications?」，点 DON'T ALLOW 后出提示「通知未授权：服务仍会运行，但系统不会显示常驻通知」（修复前无任何提示，K-66）②提示「需要「所有文件访问」权限才能浏览共享目录」并跳到系统「All files access → Canyou (dev)」页；打开开关、`appops get` 回到 `allow` 后面板「启动服务」正常（`isForeground=true`、通知回来、`GET /` 200 / 141018 B） | `a4-4-perm-notif-{denied,hint}.png`、`a4-4-perm-storage-{0,2,3}.png`（过程截图，不入库） |
| 7.8（深色跟随） | `sh /data/local/tmp/nightyes.sh`（`cmd uimode night yes`）后重开工作区；再跑 `nightno.sh` 切回 | 深色：`data-theme=dark`、`body` 背景 `rgb(16, 20, 29)`、状态栏图标转白；浅色：`rgb(244, 246, 250)`、状态栏图标转黑。修复前 `uiMode` 已是 `night`，WebView 里 `matchMedia('(prefers-color-scheme: dark)')` 仍是 `false`（K-65：WebView 看的是宿主 Activity 主题） | `a4-4-ws-dark.png` / `a4-4-ws-light.png`（过程截图，不入库） |
| 2.1（大目录） | `Download/bulk` 写 600 个文件后 `POST /api/list {"path":"/bulk"}` | `200 / 82 526 B`、`items=600`；首屏 1 810 ms（当时 `check-all` 正抢 CPU），热态 749 ms。与 PC 一样整目录一次返回，分页由前端滚动加载 | 命令输出 |
| 2.3（deflate 打包） | `zip_mode` 置 `deflate` 后 `POST /zip`（2 个文件） | `200`、`Transfer-Encoding: chunked`、**无** `Content-Length`；落盘 zip 272 B 可正常解压（2 条目 `f1.txt`/`f2.txt`） | 命令输出 |
| 2.4（限速·单连接） | `per_ip_download=1 000 000`、`total_download=2 000 000` 后下 3 MB | `963 526 B/s`（≈0.96 MB/s），限速生效 | 命令输出 |
| 2.4（限速·并发 2 连接） | 同上，同一主机并发 2 个下载 | 各 `574 539` / `562 420 B/s`，合计≈1.14 MB/s —— 两个连接共享同一份「单客户端」额度（`peerKey` 只认 IP），与 PC `internal/bandwidth/limiter.go` 同源；表 2.4 旧判据「每连接各 1 MB/s」写错了，已修正 | 命令输出 |
| 2.5（不限速） | 四项限速都设 0 后下同一 3 MB 文件 | `11 539 043 B/s`（≈11.5 MB/s）、0.27 s，与限速值 1 MB/s 时形成对照 | 命令输出 |
| 3.2a（删除） | 两端 WS（`A`/`B` 各带自己的 did）后，`A` 对自己发的消息发 `{"type":"delete","ids":[id]}` | 广播 `{"type":"deleted","clientId":A,"ids":[4]}`；重连后 `A`、`B` 都看不到 —— 主表真删 | 命令输出 |
| 3.2b（隐藏） | `B` 对 `A` 的消息发 `{"type":"hide","ids":[id]}` | 只有 `B` 自己收到 `{"type":"hidden",…}`（不广播）；重连后 `A` 仍可见、`B` 看不到 —— 设备级 tombstone | 命令输出 |
| 3.3（未读角标） | 工作区停在文件页；主机以另一台 did（`bbbb…`）连 `/ws/chat` 发消息，再点「消息」 | 两处 `[data-unread]` 由 `hidden=true` 变 `hidden=false text="4"`，且每条消息 +1（`3→4`）；聊天面板开着时再发一条，角标不再增加；点「消息」后 `hidden=true text="0"`，服务端已读水位线 `welcome.lastRead=8`（= 当时最大消息 id）、`welcome.unread` 缺省 0。DOM 读数走 WebView DevTools（`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`，debug 构建默认开启，K-68） | `s33-badge.png`（过程截图，不入库） |
| 4.4（中断→aborted） | 限速 1 MB/s 下 3 MB，`curl --max-time 1` 主动断开 | 修复前：`bytes=2 031 616 / total=3 145 728` 却记 `done`（K-67）；修复后：`status=aborted`、`bytes=1 998 848 / total=3 145 728` | 命令输出 |
| 4.5（进行中不可删） | 下载进行中对该 id 发 `{"action":"delete","ids":[id]}` | 记录仍在且 `status=running`（`active=1`），传输结束后转 `done` | 命令输出 |
| 4.6（保留条数） | `{"action":"retention","limit":2}` 后连下 3 次 | `retention=2` 回显，记录只剩最新 2 条（`f3.txt` / `f2.txt`） | 命令输出 |
| 4.7（清空） | 有 `running` 记录时发 `{"action":"clear"}` | 记录清成 0 条（含进行中那条）；传输本身不被中断（`active` 仍在途） | 命令输出 |
| 6.1（模拟器侧部分） | `svc wifi disable` 4 秒后 `svc wifi enable` | 服务全程保持 `isForeground=true`，Wi-Fi 恢复后 `GET /` 仍 `200 / 141 018 B`；AVD 只有虚拟 NAT、IP 不变，所以「换网段后地址与二维码 3 秒内刷新」仍需真机（见下方 6.x 说明） | 命令输出 |
| 7.5（新标签页预览 → 外部浏览器） | 目录页点 `示例文档.pdf` 与 `示例/样例二.txt`（`files.js` 生成 `a.blank`，带 `target="_blank"`） | 修复前：点击**完全没反应**——WebView 在默认 `setSupportMultipleWindows(false)` 下把新窗口导航整条丢弃，`shouldOverrideUrlLoading` 根本不触发（K-69）；修复后：一次点击即 `CustomTabsIntent` 拉起外部浏览器（AOSP 镜像的接管方是 `org.chromium.webview_shell/.WebViewBrowserActivity`，真机为 Chrome Custom Tabs），txt 显示正文、pdf 交给浏览器 | `s75-fixed.png` / `s75-pdf-fixed.png`（过程截图，不入库） |
| 1.1 / 1.2（API 35） | 面板「启动服务」后 `dumpsys activity services com.iserwa.canyou`，再 `GET /` | `ShareService isForeground=true foregroundId=1 types=0x40000000`，通知渠道 `canyou.share`；`GET /` `200 / 132 821 B`、`Transfer-Encoding: chunked`、`Cache-Control: no-store`，内联资产完整（1 个 `<style>`、8 个 `<script>`） | 命令输出 |
| 2.1 / 7.6a（API 35） | `POST /api/list {"path":"/"}`；单文件下载；`POST /zip` 两个示例文件 | 列表 `200`；单文件 `200 / 12 B`；zip store `200`（ASCII 名 146 B、中文名 176 B，后者解压校验条目 12 B） | 命令输出 |
| K-71（API 35 视口） | 工作区经面板「浏览器打开」拉起后，用 WebView DevTools（`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`）读 `Runtime.evaluate` | `innerHeight=754` dp = `2340/2.75=851.6` − 状态栏 49.5 − 导航栏 48；`env(safe-area-inset-top)=0`；`windowOptOutEdgeToEdgeEnforcement=true` 生效，WebView 未被系统栏覆盖、面板标题不被遮住 | 命令输出 + `api35-panel.png` / `api35-workspace.png` |
| 7.8（API 35 深色） | `cmd uimode night yes` 后重开工作区；再切回 | 深色 `data-theme=dark`、`body` 背景 `rgb(16, 20, 29)`；浅色 `rgb(244, 246, 250)`，与 API 34 一致 | `api35-workspace-dark.png` |
| 备注（API 35 `am start`） | `adb shell am start -n …WorkspaceActivity -e url …` | API 35 抛 `SecurityException: Permission Denial: … not exported from uid`（`WorkspaceActivity` 是 `exported=false`，shell uid 2000 无权）；改用面板「浏览器打开」按钮（App 自身 context 启动）后正常 | 命令输出 |

未在模拟器覆盖：真实 Wi-Fi/热点切换（6.x）、外部手机浏览器上传（2.8 的浏览器侧）、iOS Safari 与厂商浏览器（8.x）、2 GB+ 上传（2.7，模拟器写盘太慢）、Android 16 的真机窗口行为。2026-12-04 已用 Galaxy S23（Android 16 / API 36）补上 6.x、2.7、7.1、7.5、7.8、2.8、8.2、8.3 与 K-71 的结果，见 §12；仍未覆盖：iOS Safari（8.1）、双机聊天（3.1/3.2）、`targetSdk 36` 后的真正 `WindowInsets` 布局。

- 7.5（Custom Tabs）：点击链路先在模拟器覆盖（`a.blank` → `CustomTabsIntent` → 外部 Activity；AOSP 镜像的接管方是 `org.chromium.webview_shell`，K-69 之前点击无反应），2026-12-04 真机补上 Chrome Custom Tab 的实际外观与标题栏（见 §12）。
- 3.6（删除设备）：安卓端没有设备管理入口——设备增删只在 PC 桌面面板，WebUI 只展示「在线设备」列表（`chat.js` 的 `renderDevices`）。这一条对安卓不适用，跟 `DIFFERENCES.md` 的「控制面板在原生侧」一致。

- 2.8：App 内 WebView 的上传已实测（见上）。外部手机浏览器的真机侧走的是同一份 `upload.js` + 服务端 `POST /upload`，2026-12-04 在 Chrome 上完成「系统文件选择器 → 落盘 `Download/CanyouUpload`」全链路（见 §12）；`check-upload.ps1` 208 行契约与 A4-3 浏览器矩阵继续兜底。
- 6.x：AVD 只有虚拟 NAT（`wlan0 10.0.2.16` / `eth0 10.0.2.15`），关 Wi-Fi 后 `wlan0` 消失，模拟器造不出真实网段切换；真机上的换网刷新由 K-73 修复覆盖（通知每 tick 重扫 + `ConnectivityManager` 回调，见 §12）。原先「只在手动刷新时重选、属 parity」的判断不符合 PLAN 的验收要求（切换 Wi-Fi 后 IP 与二维码要刷新），已按缺陷处理。
- 7.1：模拟器的 `install -g` 只是预授权，把授权回收后再打开就能复现弹窗（见上表）；厂商 ROM 的额外拦截弹窗（安装未知应用/后台限制）仍需真机。
- 窗口外观（K-71）：`targetSdk 35` 在 Android 15+ 会触发强制 edge-to-edge。当前用 `windowOptOutEdgeToEdgeEnforcement=true` 先关掉它，保持与 API 34 模拟器实测一致的外观。已在 API 35 模拟器（AVD `canyou35`）实测：视口 `innerH=754` dp 恰好等于屏高减去系统状态栏（49.5）与导航栏（48），`env(safe-area-inset-top)=0`，面板标题不被状态栏遮住（见上表「K-71（API 35 视口）」）。该开关在 Android 16 上仍对 `targetSdk ≤ 35` 生效（真机见 §12），`targetSdk` 升到 36 后必须改成真正的 `WindowInsets` 布局。验收时看：状态栏/导航栏是否遮住面板顶部标题、工作区是否出现双层留白。

## 12. 真机实测记录（2026-12-04，Galaxy S23 / Android 16）

环境：Samsung Galaxy S23，Android 16（API 36），1080×2340 / dpr 3.0，安装 `targetSdk 35` 的 debug APK；手机与主机同处一个 Wi-Fi。设备地址脱敏为 `192.0.2.18:8080`，热点场景脱敏为 `198.51.100.57:8080`、接入主机 `198.51.100.213`。截图在 `.toolchain/shots/`（过程图，不入库），命令同 §10。测前先确认手机没有开全局代理/VPN：Clash TUN 会拦掉主机的入站 TCP（表现是服务明明在跑却连不上，见 K-76）。

| 条目 | 操作 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1.1 / 1.2 | 面板「启动服务」；主机 `GET http://192.0.2.18:8080/` | `ShareService isForeground=true foregroundId=1 types=0x40000000`；通知文案 `http://192.0.2.18:8080`；目录页 `200 / 132 827 B` | `real-panel-running.png` / `real-home-notif.png`（过程图） |
| 1.3（Home） | 服务运行中按 Home 键 | `isForeground=true` 不变，带 did 的 `GET /` 仍 `200 / 132 827 B`，常驻通知还在 | 命令输出 |
| 1.4（划卡） | 从最近任务划掉卡片（`input swipe 540 1100 540 100 100`） | **不通过**：One UI 8 把划卡当作强制停止——`ApplicationExitInfo #0 pid=2062 reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) description=stop com.iserwa.canyou due to MARs #2`，进程与 `ShareService` 一起消失、主机 `GET` 连不上；`stopWithTask=false` 在三星上不被遵守。重进 App 可恢复（见 1.6）。注：One UI 不支持 `am task remove`；第一次较轻的滑动只是切回 `WorkspaceActivity`，不算划卡。 | 命令输出 + `real-recents.png`（过程图）；坑位 K-74 |
| 1.5（息屏 10 分钟） | `svc power stayon false` 后按电源键息屏，60 s 与 10 min 各取一次文件 | **不通过**：`mWakefulness=Dozing`；进程 6512 仍活着且 `isForeground=true`、`isFrozen=false`，但 `curl` 60 s 时 `MID-DL STATUS=000`、10 min 时 `END-GET STATUS=000`；手机本机 loopback `nc` 与 USB `adb forward` 同样 000、随后 adb 掉线。doze 白名单为空；当时电池保护上限 80%，USB 不在充电（`AC powered=false`），系统按纯电池进入深度 doze。属系统省电行为而非进程被杀；缓解方式见 K-75。 | 命令输出；坑位 K-75 |
| 1.6（恢复） | 1.4 之后重进 App | 新进程 `pid=6512`，`ShareService isForeground=true`，通知文案与地址回来 | 命令输出 |
| 2.7（2 GB+ 上传） | `Content-Length: 2147483649` 的 `POST /upload` | `413`、`{"ok":false,"message":"上传解析失败或文件过大",…}`、`Connection: close`，服务未中断。恰好 2 GiB（`2147483648`）不触发——判据是 `contentLength > maxBytes`，与代码里 Go 侧同形的严格大于一致 | `.toolchain/up413c-{headers,body}.txt`（过程文件） |
| 6.1（换网刷新） | 关 Wi-Fi 再开；开热点（AP+STA 并发） | 关 Wi-Fi 后通知与面板立即刷新为「未找到局域网IP」；恢复 Wi-Fi 后地址回到 `192.0.2.18`；开热点后通知在一个 3 s 周期内切到 `198.51.100.57`，面板与二维码同步。修复前通知与面板都会停在旧地址，见 K-73。 | `real-wifi-off.png` / `real-net-off-fixed.png` / `real-hotspot-panel.png`（过程图） |
| 6.2（仅移动数据） | 关 Wi-Fi、只留移动数据后看面板 | 判据同 PC：提示「未找到局域网IP」，不伪造可用地址 | `real-net-off-fixed.png`（过程图） |
| 6.3（热点） | 主机接入手机热点后访问面板地址 | 通过：主机（`198.51.100.213`）`GET http://198.51.100.57:8080/` → `200 / 132 827 B`，目录页可打开 | `real-hotspot-index.html`（过程文件） |
| 7.1（厂商权限） | 首次启动；SAF 选上传目录 | 通知权限走三星权限控制器弹窗，允许后正常；`MANAGE_EXTERNAL_STORAGE` 经 `appops` 核对为 `allow`。**厂商差异**：SAF 中 `Download` 根目录不可选（「无法使用此文件夹」），需新建/选择子目录（本次为 `Download/CanyouUpload`）后才能授权 | `real-perm-notif.png` / `real-saf-*.png` / `real-upload-set.png`（过程图） |
| 7.8（深浅色） | 系统深色/浅色下开工作区，CDP 读 DOM | 深色 `data-theme=dark`、`bg=rgb(16, 20, 29)`；浅色 `bg=rgb(244, 246, 250)`，与模拟器一致 | `real-workspace-a16.png` / `real-workspace-a16-light.png`（过程图） |
| K-71（Android 16 窗口） | 工作区 DevTools 读视口与 inset | `innerH=738` = `screen.height 780` − 状态栏 27 − 导航栏 15（CSS px），`env(safe-area-inset-top/bottom)=0`；`targetSdk 35` 下开关仍生效，面板标题不被系统栏遮挡 | 命令输出 |
| 8.2（Android Chrome） | Chrome 打开面板地址 | 目录页正常渲染（经 `VIEW` intent 交给 Chrome）。下载/预览/视频拖动未逐项走 | `real-chrome-view.png`（过程图） |
| 7.5（Custom Tab） | 工作区点目录里的 txt（`示例文本.txt`）→ 新标签页预览 | 通过：一次点击即拉起 Chrome Custom Tab，`topResumedActivity=com.android.chrome/…customtabs.CustomTabActivity`，工具栏带页面标题、正文正常渲染，不再是无反应（K-69） | `real-customtab.png`（过程图） |
| 8.3（Samsung Internet） | `VIEW` intent 打开面板地址 | 通过：首次启动要先过两级隐私同意（勾「全选」再「同意」）；过完后目录页正常渲染，文件列表、上传入口、底部「文件/消息」页签都在。拒绝新闻资讯的第三方声明不影响页面本身 | `real-sbrowser5.png`（过程图） |
| 2.8（外部浏览器上传） | Chrome 打开目录页 → 上传文件 → 系统文件选择器选 3.2 MB JPG → 点「上传文件」 | 通过：Chrome 首次打开选择器会先弹相机/麦克风授权（都拒绝即可），随后进入 DocumentsUI/我的文件；所选文件落到 `Download/CanyouUpload/示例照片.jpg`（3 360 551 B），悬浮窗显示绿色「上传成功」。同一路径用 CDP 直接构造 `File` 提交也返回 `{"ok":true,…}`，与 App 内 WebView 上传一致 | `real-chrome-upload7.png`（过程图） |

仍未执行：8.1 iOS Safari、3.1/3.2 双机聊天、`targetSdk 36` 的 `WindowInsets` 布局。
