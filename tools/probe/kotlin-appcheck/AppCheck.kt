// A3-1 / A3-2 / A3-5 / A3-6 的桌面验证：把「服务生命周期」与两条纯逻辑（权限分档、SAF 路径）
// 放在同一进程里真跑一遍。
//
// 能在这里验证的原因：`ServerController` 刻意不依赖 Android API（目录、资产、存储都由调用方注入），
// 所以真起 HttpServer、真读配置、真走 `/gate/unlock` 都与设备上一致；UI/通知这类只能靠编译与代码审阅。
package probe

import com.iserwa.canyou.api.DirectoryAssets
import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.app.DownloadNaming
import com.iserwa.canyou.app.Permissions
import com.iserwa.canyou.app.PostDownload
import com.iserwa.canyou.app.PreviewRouting
import com.iserwa.canyou.app.SelfEnroll
import com.iserwa.canyou.app.SelfIdentity
import com.iserwa.canyou.app.ServerController
import com.iserwa.canyou.app.StorageAccess
import com.iserwa.canyou.app.Texts
import com.iserwa.canyou.bandwidth.BandwidthLimits
import com.iserwa.canyou.config.AppConfig
import com.iserwa.canyou.config.AppConfigStore
import com.iserwa.canyou.config.ZIP_MODE_DEFLATE
import com.iserwa.canyou.config.ZIP_MODE_STORE
import com.iserwa.canyou.config.hashAccessPassword
import com.iserwa.canyou.store.MemoryDeviceStore
import com.iserwa.canyou.store.MemoryDownloadDb
import com.iserwa.canyou.store.MemoryMessageStore
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.DownloadRecord
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import kotlin.system.exitProcess

private const val DID = "0123456789abcdef"

private var failures = 0

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (!ok) failures++
    println((if (ok) "check ok: " else "check FAIL: ") + name + if (detail.isEmpty()) "" else " | " + detail)
}

private val client: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(5))
    .version(HttpClient.Version.HTTP_1_1)
    .build()

fun main(args: Array<String>) {
    val root = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/appcheck")
    if (root.exists() && !root.deleteRecursively()) {
        System.err.println("清理工作目录失败: $root")
        exitProcess(2)
    }
    val view = File(root, "view").apply { mkdirs() }
    val upload = File(root, "upload").apply { mkdirs() }
    val cache = File(root, "cache").apply { mkdirs() }
    File(view, "a.txt").writeText("hello", StandardCharsets.UTF_8)

    val favicon = File("internal/assets/favicon-128x128.ico")
    check("favicon 夹具存在", favicon.isFile, favicon.path)

    val devices = MemoryDeviceStore()
    val downloads = DownloadStore(MemoryDownloadDb())
    val controller = ServerController(
        configFile = File(root, "config/config.json"),
        tempDir = cache,
        downloads = downloads,
        devices = devices,
        messages = MemoryMessageStore(devices = devices),
        assets = DirectoryAssets(File("internal/webui")),
        favicon = favicon.readBytes(),
        version = "2.0.0",
        enrollSelf = SelfEnroll::unlock,
    )

    // ---- 配置校验文案（照 PC 的 text.go） ----
    val base = AppConfig(directory = view.path, uploadDirectory = upload.path, port = freePort().toString())
    check("空目录被拦", controller.start(base.copy(directory = "")) == "请先选择查看目录")
    check("空端口文案", controller.start(base.copy(port = "")) == "端口不能为空：请输入 1-65535 的数字", controller.start(base.copy(port = "")).orEmpty())
    check("非法端口文案", controller.start(base.copy(port = "70000")) == "端口 \"70000\" 非法：仅允许 1-65535 的数字", controller.start(base.copy(port = "70000")).orEmpty())
    check("上传目录不存在被拦", controller.start(base.copy(uploadDirectory = File(root, "nope").path))
        == "上传目录不存在：${File(root, "nope").path}")
    check("校验失败不改变运行状态", !controller.isRunning())

    // ---- 启停 ----
    check("首次启动成功", controller.start(base) == null)
    check("运行状态与端口", controller.isRunning() && controller.port() == base.port.toInt(), controller.port().toString())
    var response = get("http://127.0.0.1:${controller.port()}/")
    check("GET / 200", response.statusCode() == 200, response.statusCode().toString())
    check("GET / 单页壳", text(response).contains("Canyou"))
    check("重复启动被拦", controller.start(base) == "服务已在运行中")
    check("配置文件已落盘", File(root, "config/config.json").isFile)
    check("配置可回读", AppConfigStore(File(root, "config/config.json")).load().directory == view.path)

    // ---- 设密码 + App 自身免密（A3-5） ----
    val secret = "secret"
    val protected = base.copy(password = secret, passwordHash = hashAccessPassword(secret))
    check("保存密码配置", controller.save(protected) == null)
    response = get("http://127.0.0.1:${controller.port()}/", mapOf("Accept" to "text/html"))
    check("未授权导航出密码页", response.statusCode() == 200 && text(response).contains("/gate/unlock"))
    check("自身 did 未注入时跳过登记", !devices.allowedIds().contains(DID))
    controller.setSelfDid(DID)
    check("自身免密登记成功", SelfEnroll.unlock(controller.port(), DID, secret))
    check("门禁名单已写入", devices.allowedIds().contains(DID), devices.info(DID)?.name.orEmpty())
    response = get("http://127.0.0.1:${controller.port()}/", mapOf("X-Device-ID" to DID))
    check("免密后直达目录页", response.statusCode() == 200 && text(response).contains("Canyou"))
    check("密码错不登记", !SelfEnroll.unlock(controller.port(), "fedcba9876543210", "wrong"))

    // ---- 打包模式热更新 ----
    check("切到 deflate", controller.save(protected.copy(zipMode = ZIP_MODE_DEFLATE)) == null)
    response = postForm("http://127.0.0.1:${controller.port()}/zip?did=$DID", "paths=a.txt&base=")
    check("deflate 无 Content-Length", response.statusCode() == 200 && !response.headers().firstValue("content-length").isPresent,
        response.headers().map().toString())
    check("切回 store", controller.save(protected.copy(zipMode = ZIP_MODE_STORE)) == null)
    response = postForm("http://127.0.0.1:${controller.port()}/zip?did=$DID", "paths=a.txt&base=")
    val declared = response.headers().firstValue("content-length").orElse("-1").toLongOrNull() ?: -1
    check("store 长度等于实体", response.statusCode() == 200 && declared == response.body().size.toLong(), "$declared vs ${response.body().size}")

    // ---- 中断下载记为 aborted（K-67）----
    // 客户端中途断开时写响应会失败，标志必须在 `serveFile` 的 finally 收尾之前
    // 落到 request 上，否则记录会以 done 收尾（模拟器上复现：bytes=2 031 616 / total=3 145 728 却是 done）
    val big = File(view, "big.bin").apply { writeBytes(ByteArray(4 * 1024 * 1024)) }
    check("写中断用例夹具", big.length() == 4L * 1024 * 1024, big.length().toString())
    check("限速到 1 MB/s（留出中断窗口）",
        controller.save(protected.copy(bandwidth = BandwidthLimits(0, 1_000_000, 0, 2_000_000))) == null)
    run {
        val socket = Socket("127.0.0.1", controller.port())
        socket.setSoLinger(true, 0) // 关闭时直接发 RST，不排空缓冲
        socket.getOutputStream().write(
            "GET /big.bin?cy=download&did=$DID HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                .toByteArray(StandardCharsets.ISO_8859_1),
        )
        socket.getOutputStream().flush()
        socket.getInputStream().read(ByteArray(8192))
        socket.close() // 不复用连接，直接断，等价于用户取消下载
    }
    var interrupted: DownloadRecord? = null
    for (attempt in 0 until 60) {
        Thread.sleep(200)
        interrupted = downloads.load(DID, 0).firstOrNull { it.name == "big.bin" && it.status != "running" }
        if (interrupted != null) break
    }
    check("中断的下载记为 aborted",
        interrupted?.status == "aborted" && interrupted.bytes < interrupted.total,
        "status=" + interrupted?.status + " bytes=" + interrupted?.bytes + "/" + interrupted?.total)
    check("中断后限速复位", controller.save(protected.copy(bandwidth = BandwidthLimits.defaults())) == null)

    // ---- 限速校验与热更新 ----
    check("非法限速不落盘", controller.save(protected.copy(bandwidth = BandwidthLimits(-1, 0, 0, 0))) != null)
    check("合法限速生效", controller.save(protected.copy(bandwidth = BandwidthLimits.defaults())) == null)

    // ---- 换端口重启 ----
    val nextPort = freePort()
    check("重启到新端口", controller.restart(protected.copy(port = nextPort.toString())) == null)
    check("新端口可访问", get("http://127.0.0.1:$nextPort/", mapOf("X-Device-ID" to DID)).statusCode() == 200)
    check("重启后配置已保存", AppConfigStore(File(root, "config/config.json")).load().port == nextPort.toString())

    controller.stop()
    check("停止后不再运行", !controller.isRunning())
    check("停止后端口释放", canBind(nextPort), nextPort.toString())

    // ---- A3-2 权限分档 ----
    val p29 = Permissions.plan(29)
    val p30 = Permissions.plan(30)
    val p33 = Permissions.plan(33)
    val p34 = Permissions.plan(34)
    check("29 走读外部存储", p29.legacyRead && !p29.needsAllFiles && p29.runtime.isEmpty())
    check("30 走所有文件访问", p30.needsAllFiles && !p30.legacyRead && p30.runtime.isEmpty())
    check("33 追加通知权限", p33.needsAllFiles && p33.runtime == listOf(Permissions.POST_NOTIFICATIONS))
    check("34 与 33 的运行时一致", p34 == p33)
    check("存储就绪判定 30+", Permissions.storageReady(30, true, false) && !Permissions.storageReady(30, false, true))
    check("存储就绪判定 29", Permissions.storageReady(29, false, true) && !Permissions.storageReady(29, false, false))

    // ---- A3-6 SAF 树 URI 映射 ----
    // 期望值用 File(...).path 拼：文件分隔符是平台相关的，安卓上就是 `/`
    fun path(vararg parts: String): String = File(parts.joinToString("/")).path
    fun tree(uri: String): String? = StorageAccess.realPathForTreeUri(uri)?.path
    check("primary:Download", tree("content://com.android.externalstorage.documents/tree/primary%3ADownload") == path("/storage/emulated/0", "Download"),
        tree("content://com.android.externalstorage.documents/tree/primary%3ADownload").orEmpty())
    check("primary 子目录", tree("content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FCamera") == path("/storage/emulated/0", "DCIM", "Camera"),
        tree("content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FCamera").orEmpty())
    check("SD 卡卷", tree("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMusic") == path("/storage/1A2B-3C4D", "Music"),
        tree("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMusic").orEmpty())
    check("卷根", tree("content://com.android.externalstorage.documents/tree/primary%3A") == path("/storage/emulated/0"),
        tree("content://com.android.externalstorage.documents/tree/primary%3A").orEmpty())
    check("中文目录", tree("content://com.android.externalstorage.documents/tree/primary%3A%E4%B8%AD%E6%96%87") == path("/storage/emulated/0", "中文"),
        tree("content://com.android.externalstorage.documents/tree/primary%3A%E4%B8%AD%E6%96%87").orEmpty())
    check("拒绝其它 provider", tree("content://com.google.android.apps.docs.storage/tree/primary%3ADownload") == null)
    check("拒绝 ..", tree("content://com.android.externalstorage.documents/tree/primary%3A..%2Fetc") == null)
    check("拒绝绝对相对路径", tree("content://com.android.externalstorage.documents/tree/primary%3A%2Fetc") == null)
    check("拒绝坏转义", tree("content://com.android.externalstorage.documents/tree/primary%3ADown%2") == null)
    check("拒绝 home 卷", StorageAccess.pathForDocumentId("home:") == null)
    check("拒绝无冒号", StorageAccess.pathForDocumentId("primary") == null)
    check("document 形态同样支持", tree("content://com.android.externalstorage.documents/document/primary%3AMusic%2Fa.mp3") == path("/storage/emulated/0", "Music", "a.mp3"),
        tree("content://com.android.externalstorage.documents/document/primary%3AMusic%2Fa.mp3").orEmpty())

    // ---- A3-5 请求体形状 ----
    val body = String(SelfEnroll.requestBody(DID, "a\"b"), StandardCharsets.UTF_8)
    check("登记请求体带 did/name", body.contains("\"did\":\"$DID\"") && body.contains("\"name\":\"Android\""), body)
    check("登记请求体转义引号", body.contains("a\\\"b"), body)

    // ---- A3-4 第 5 条：新标签页预览的接管口径（与 files.js 的 kindOf 同序）----
    check("kindOf 图片", PreviewRouting.kindOf("a.PNG") == "image")
    check("kindOf 视频", PreviewRouting.kindOf("a.webm") == "video")
    check("kindOf 音频", PreviewRouting.kindOf("a.flac") == "audio")
    check("kindOf 文本类", PreviewRouting.kindOf("README.md") == "blank" && PreviewRouting.kindOf("x.pdf") == "blank")
    check("kindOf 普通文件", PreviewRouting.kindOf("a.zip") == "")
    check("PDF 预览交浏览器", PreviewRouting.opensInBrowser("http://127.0.0.1:8080/a.pdf?did=$DID&cy=preview"))
    check("图片预览留 WebView", !PreviewRouting.opensInBrowser("http://127.0.0.1:8080/a.jpg?did=$DID&cy=preview"))
    check("目录页留 WebView", !PreviewRouting.opensInBrowser("http://127.0.0.1:8080/sub/?did=$DID"))
    check("只认本机服务", PreviewRouting.isLocalService("http://127.0.0.1:8080/") &&
        PreviewRouting.isLocalService("http://localhost:1/") && !PreviewRouting.isLocalService("http://192.168.1.5:8080/"))

    // ---- A3-4 第 4 条：下载文件名 ----
    check("RFC 5987 文件名", DownloadNaming.fileName("attachment; filename*=UTF-8''%E4%B8%AD%E6%96%87.zip", "http://x/y") == "中文.zip",
        DownloadNaming.fileName("attachment; filename*=UTF-8''%E4%B8%AD%E6%96%87.zip", "http://x/y"))
    check("引号文件名", DownloadNaming.fileName("attachment; filename=\"a b.zip\"", "http://x/y") == "a b.zip")
    check("无头回退 URL", DownloadNaming.fileName(null, "http://x/dir/e.txt?did=1") == "e.txt")
    check("路径分隔符被替换", DownloadNaming.fileName("attachment; filename=\"../etc/passwd\"", "http://x/y") == ".._etc_passwd")
    check("空名兜底", DownloadNaming.fileName(null, "http://x/") == "download")

    // ---- A3-4 第 4 条（POST 分支，K-63）：打包下载交给原生 ----
    check("只接管 /zip 提交", PostDownload.targetUrl("http://127.0.0.1:8080", "/zip?did=$DID") == "http://127.0.0.1:8080/zip?did=$DID",
        PostDownload.targetUrl("http://127.0.0.1:8080", "/zip?did=$DID"))
    check("不接管其它 POST", PostDownload.targetUrl("http://127.0.0.1:8080", "/upload?did=$DID").isEmpty() &&
        PostDownload.targetUrl("http://127.0.0.1:8080", "/api/downloads").isEmpty() &&
        PostDownload.targetUrl("http://127.0.0.1:8080", "/zipper").isEmpty())
    check("注入脚本只拦 zip 表单", PostDownload.bridgeScript().contains("action.indexOf('/zip')") &&
        PostDownload.bridgeScript().contains("window.CanyouNative.postDownload"))
    val dlDir = File(root, "downloads").apply { mkdirs() }
    check("无重名用原名", PostDownload.uniqueFile(dlDir, "a.zip").name == "a.zip")
    File(dlDir, "a.zip").writeText("x")
    check("重名插 (1)", PostDownload.uniqueFile(dlDir, "a.zip").name == "a(1).zip")
    File(dlDir, "a(1).zip").writeText("x")
    check("重名继续递增", PostDownload.uniqueFile(dlDir, "a.zip").name == "a(2).zip")
    File(dlDir, ".bashrc").writeText("x")
    check("点文件整名当扩展", PostDownload.uniqueFile(dlDir, ".bashrc").name == "(1).bashrc")

    // ---- A3-4 第 7 条 / A3-5：App 自己的 did 合法且稳定 ----
    val did = SelfIdentity.randomDid()
    check("随机 did 合法", DeviceRules.validId(did) && did.length == 26, did)
    check("两次生成不同", SelfIdentity.randomDid() != SelfIdentity.randomDid())

    // ---- A3-3：面板文案与 PC 的 text.go 同字（抽查既有共享字段）----
    val textGo = File("internal/desktop/text.go").takeIf { it.isFile }?.readText().orEmpty()
    fun goConst(name: String): String? =
        Regex("$name\\s*=\\s*\"([^\"]*)\"").find(textGo)?.groupValues?.get(1)
    check("文案：查看目录", goConst("labelDirectory") == Texts.LABEL_DIRECTORY, goConst("labelDirectory").orEmpty())
    check("文案：上传目录", goConst("labelUploadDir") == Texts.LABEL_UPLOAD_DIR)
    check("文案：本机IP", goConst("labelLocalIP") == Texts.LABEL_LOCAL_IP)
    check("文案：端口", goConst("labelPort") == Texts.LABEL_PORT)
    check("文案：访问密码", goConst("labelGatePass") == Texts.LABEL_GATE_PASS)
    check("文案：选择目录", goConst("buttonChooseDir") == Texts.BUTTON_CHOOSE_DIR)
    check("文案：刷新", goConst("buttonRefreshIP") == Texts.BUTTON_REFRESH_IP)
    check("文案：启动服务", goConst("buttonStart") == Texts.BUTTON_START)
    check("文案：停止服务", goConst("buttonStop") == Texts.BUTTON_STOP)
    check("文案：复制地址", goConst("buttonCopyURL") == Texts.BUTTON_COPY_URL)
    check("文案：浏览器打开", goConst("buttonOpen") == Texts.BUTTON_OPEN)
    check("文案：传输限速", goConst("buttonBandwidth") == Texts.BUTTON_BANDWIDTH)
    check("文案：保存并应用", goConst("buttonSaveBandwidth") == Texts.BUTTON_SAVE_BANDWIDTH)
    check("文案：打包直装", goConst("buttonZipStore") == Texts.BUTTON_ZIP_STORE)
    check("文案：打包压缩", goConst("buttonZipDeflate") == Texts.BUTTON_ZIP_DEFLATE)
    check("文案：未运行", goConst("statusIdle") == Texts.STATUS_IDLE)
    check("文案：运行中", goConst("statusRunning") == Texts.STATUS_RUNNING)
    check("文案：请先选择目录", goConst("msgNeedDir") == Texts.MSG_NEED_DIR)
    check("文案：限速提示", goConst("textBandwidthHint") == Texts.BANDWIDTH_HINT)
    check("文案：二维码分组", goConst("textGroupQR") == Texts.GROUP_QR)
    check("文案：参数分组", goConst("textGroupShare") == Texts.GROUP_SHARE)
    check("文案：端口范围", goConst("textPortRangeHint") == Texts.PORT_RANGE_HINT)
    check("文案：未设置密码", goConst("hintPassOff") == Texts.HINT_PASS_OFF)
    check("文案：已启用密码", goConst("hintPassOn") == Texts.HINT_PASS_ON)
    check("文案：单客户端", goConst("labelBandwidthPerIP") == Texts.LABEL_BANDWIDTH_PER_IP)
    check("文案：所有客户端", goConst("labelBandwidthTotal") == Texts.LABEL_BANDWIDTH_TOTAL)
    check("文案：上传方向", goConst("labelBandwidthUpload") == Texts.LABEL_BANDWIDTH_UPLOAD)
    check("文案：下载方向", goConst("labelBandwidthDownload") == Texts.LABEL_BANDWIDTH_DOWNLOAD)

    if (failures != 0) {
        println("App 外壳检查失败: $failures 项")
        exitProcess(1)
    }
    println("App 外壳检查通过")
}

// ---- 辅助 ----

private fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResponse<ByteArray> {
    val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).GET()
    for ((name, value) in headers) builder.header(name, value)
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
}

private fun postForm(url: String, form: String): HttpResponse<ByteArray> {
    val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray(StandardCharsets.UTF_8)))
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
}

private fun text(response: HttpResponse<ByteArray>): String = String(response.body(), StandardCharsets.UTF_8)

private fun freePort(): Int = ServerSocket(0).use { it.localPort }

private fun canBind(port: Int): Boolean = try {
    ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("0.0.0.0", port)) }
    true
} catch (e: Exception) {
    false
}
