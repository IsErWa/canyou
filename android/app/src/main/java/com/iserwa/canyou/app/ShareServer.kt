package com.iserwa.canyou.app

import com.iserwa.canyou.api.ApiRoutes
import com.iserwa.canyou.api.DownloadRecorder
import com.iserwa.canyou.api.DownloadsApi
import com.iserwa.canyou.api.FilesData
import com.iserwa.canyou.api.GateApi
import com.iserwa.canyou.api.IndexRenderer
import com.iserwa.canyou.api.ListApi
import com.iserwa.canyou.api.UploadApi
import com.iserwa.canyou.api.WebAssets
import com.iserwa.canyou.api.ZipApi
import com.iserwa.canyou.api.fileDisplayName
import com.iserwa.canyou.api.fileKind
import com.iserwa.canyou.api.statFile
import com.iserwa.canyou.bandwidth.BandwidthLimits
import com.iserwa.canyou.bandwidth.BandwidthManager
import com.iserwa.canyou.bandwidth.Direction
import com.iserwa.canyou.chat.ChatManager
import com.iserwa.canyou.config.ZIP_MODE_DEFLATE
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.HttpServer
import com.iserwa.canyou.share.FileServer
import com.iserwa.canyou.share.PathUtil
import com.iserwa.canyou.store.DeviceRepository
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.MessageStore
import java.io.File
import java.io.IOException
import java.net.BindException

/**
 * A3-1 的路由装配：`HttpServer` + `GateApi.wrap` + 各 `*Api` + `ChatManager` 拼成真服务。
 *
 * 逐条对应 `internal/server/server.go` 的 `FileServer` 与两张 Handler：
 * - 门禁包在最外层（`gate.Wrap`），`/gate/` 前缀永远可达；
 * - 顶层先分流 `/ws/chat` 与 `/favicon.ico`（`server/handler.go`），其余交给共享处理器；
 * - 共享处理器按 `upload → downloads → zip → list → 目录 → 单文件` 的顺序判定
 *   （`share/handler.go`，顺序改了就会改变 `?cy=preview` 之类的行为）；
 * - 下载记账与限速的配对方式照 PC：先登记在途传输，再开限速配额，写完收尾。
 *
 * 平台差异只有资源来路与库来路：`LocalStore` 由外壳传入（安卓是 SQLite），
 * 前端资产由 [WebAssets] 注入（安卓读 APK assets），因此本类不依赖任何 Android API，
 * 可以在桌面 JVM 上直接起服务做冒烟对拍。
 *
 * @param viewDir 浏览下载目录（对应 PC 的 `viewDir`）
 * @param uploadDir 上传落盘目录；null 表示未配置，页面会隐藏上传入口（`CanUpload=false`）
 * @param tempDir 上传中间文件的临时目录
 */
class ShareServer(
    private val viewDir: File,
    private val uploadDir: File?,
    private val tempDir: File,
    private val version: String,
    downloads: DownloadStore,
    devices: DeviceRepository,
    messages: MessageStore,
    assets: WebAssets,
    private val favicon: ByteArray? = null,
) : AutoCloseable {

    private val lock = Any()

    private val limits = BandwidthManager()

    private val recorder = DownloadRecorder(downloads)

    private val downloadsStore = downloads

    private val chat = ChatManager(devices) { messages }

    private val files = FileServer(viewDir)

    private val listApi = ListApi(viewDir)

    private val uploadApi = UploadApi(uploadDir, tempDir, limits)

    private val downloadsApi = DownloadsApi(recorder)

    private val renderer = IndexRenderer(assets)

    private val gate = GateApi(devices, version) { request -> renderer.renderGate(request.target, version) }

    private val handler: HttpServer.Handler = gate.wrap(HttpServer.Handler { request, response -> route(request, response) })

    private var server: HttpServer? = null

    /** 打包模式：true = store（默认，可预报总大小），false = deflate；可热切换 */
    @Volatile
    private var zipStore = true

    /** 实际监听端口；未启动时为 0 */
    val port: Int get() = synchronized(lock) { server?.port ?: 0 }

    fun isRunning(): Boolean = synchronized(lock) { server != null }

    fun chatEnabled(): Boolean = chat.enabled()

    /**
     * 在 `0.0.0.0:port` 起服务。已在运行时抛「服务已在运行中」，端口被占用时抛中文提示，
     * 与 PC 的 `ErrServerAlreadyRunning` / `listenError` 文案对齐。
     */
    fun start(port: Int) {
        val created = synchronized(lock) {
            if (server != null) throw IllegalStateException("服务已在运行中")
            val bound = try {
                HttpServer(port, handler)
            } catch (e: BindException) {
                throw IllegalStateException("端口 $port 已被占用，请更换端口", e)
            } catch (e: IOException) {
                throw IllegalStateException("启动服务失败: ${e.message}", e)
            }
            try {
                chat.enable()
            } catch (e: Exception) {
                // 消息打开失败不影响文件共享（与 PC 只打日志一致）
                System.err.println("打开消息失败: ${e.message}")
            }
            try {
                // 进程重启前遗留的 running 记录不可能再被更新，统一改写为 aborted
                downloadsStore.markStaleRunning()
            } catch (e: Exception) {
                System.err.println("清理遗留下载记录失败: ${e.message}")
            }
            server = bound.start()
            bound
        }
        if (created.port == 0) throw IllegalStateException("启动服务失败: 端口未绑定")
    }

    /** 关闭服务并释放端口；空闲状态下调用无副作用 */
    fun stop() {
        synchronized(lock) {
            val current = server ?: return
            server = null
            chat.disable()
            current.close()
        }
    }

    override fun close() = stop()

    /** 热更新门禁密码哈希；空串取消密码，已授权名单不变 */
    fun setPasswordHash(hash: String) = gate.setPasswordHash(hash)

    /** 热更新限速；返回错误文案，null 表示已生效 */
    fun setBandwidthLimits(value: BandwidthLimits): String? = limits.update(value)

    /** 热更新打包模式；非 deflate 一律按 store 处理 */
    fun setZipMode(mode: String) {
        zipStore = mode != ZIP_MODE_DEFLATE
    }

    fun zipIsStore(): Boolean = zipStore

    /**
     * 全设备在途传输数（安卓侧通知栏用；PC 没有这条查询，各 `*Api` 的语义不受影响）。
     * 直接读记账器的 active 表，与 `/api/downloads` 的 `active` 同源。
     */
    fun activeTransferCount(): Int = recorder.activeTotal()

    // ---- 路由（照 server/handler.go 与 share/handler.go 的顺序） ----

    private fun route(request: HttpRequest, response: HttpResponse) {
        when (request.decodedPath()) {
            ApiRoutes.CHAT -> {
                chat.serveWebSocket(request, response)
                return
            }

            ApiRoutes.FAVICON -> {
                serveFavicon(response)
                return
            }
        }
        serveShare(request, response)
    }

    private fun serveShare(request: HttpRequest, response: HttpResponse) {
        val path = request.decodedPath()
        when {
            path == ApiRoutes.UPLOAD -> uploadApi.serve(request, response)
            path == ApiRoutes.DOWNLOADS -> downloadsApi.serve(request, response)
            path == ApiRoutes.ZIP -> serveZip(request, response)
            path == ApiRoutes.LIST -> listApi.serve(request, response)
            isDirectoryPath(path) -> serveIndexPage(request, response)
            else -> serveFile(request, response)
        }
    }

    /** `/zip`：每次请求新开一份限速配额，打包器用完即关（对应 Go 的 `limits.Open` + `defer Close`） */
    private fun serveZip(request: HttpRequest, response: HttpResponse) {
        val transfer = limits.open(request.remoteAddr, Direction.DOWNLOAD)
        try {
            val zip = ZipApi(viewDir, { zipStore }, recorder, limiter = transfer)
            zip.serve(request, response)
        } finally {
            transfer.close()
        }
    }

    /** 目录页：单页壳，列表由前端 POST `/api/list` 取；版本为空时显示 `dev` */
    private fun serveIndexPage(request: HttpRequest, response: HttpResponse) {
        val data = FilesData(
            canUpload = uploadDir != null,
            canChat = chat.enabled(),
            clientIP = DeviceRules.peerIp(request.remoteAddr),
            version = version,
        )
        response.header("Cache-Control", "no-store")
        response.header("Content-Type", "text/html; charset=utf-8")
        response.write(renderer.renderFiles(data))
    }

    /** 单文件下载 / 预览：`?cy=` 标注意图，缺省按 Range 头兜底判为预览（`fileKind`） */
    private fun serveFile(request: HttpRequest, response: HttpResponse) {
        val path = request.decodedPath()
        val tracker = recorder.begin(request, fileKind(request), fileDisplayName(path), statFile(viewDir, path), 1, 0)
        val transfer = limits.open(request.remoteAddr, Direction.DOWNLOAD)
        try {
            files.serve(request, response, limiter = transfer, transfer = tracker)
        } finally {
            transfer.close()
            tracker?.complete(request, response.header("Content-Length")?.toLongOrNull(), request.aborted)
        }
    }

    private fun serveFavicon(response: HttpResponse) {
        val icon = favicon ?: throw IllegalStateException("缺少 favicon.ico")
        response.header("Content-Type", "image/x-icon")
        response.header("Cache-Control", "max-age=86400")
        response.write(icon)
    }

    /** `share.isDirectoryPath`：clean 收敛后映射到 `viewDir` 下，是目录才走页面壳 */
    private fun isDirectoryPath(urlPath: String): Boolean {
        val name = PathUtil.clean("/$urlPath")
        val target = if (name == "/") viewDir else File(viewDir, name.substring(1))
        return target.isDirectory
    }
}
