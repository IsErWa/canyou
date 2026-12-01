package com.iserwa.canyou.app

import com.iserwa.canyou.api.WebAssets
import com.iserwa.canyou.config.AppConfig
import com.iserwa.canyou.config.AppConfigStore
import com.iserwa.canyou.config.hashAccessPassword
import com.iserwa.canyou.store.DeviceRepository
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.MessageStore
import java.io.File

/**
 * A3-1 的「服务生命周期」：把配置、存储、前端资产和 [ShareServer] 串起来，
 * 让 `ShareService`（通知）与 `MainActivity`（面板）都只跟这一个门面打交道。
 *
 * 这一层**刻意不碰 Android API**：目录由调用方给出（安卓取 `Environment` 的下载目录、
 * 探针取临时目录），因此可以在桌面 JVM 上真起服务做端到端验证（`check-app.ps1`）。
 *
 * 校验文案照 `internal/desktop`：空目录 =「请先选择查看目录」，空端口与非法端口两条
 * 分别对应 `errEmptyPort` / `errInvalidPort`（`text.go`）。
 *
 * @param tempDir 上传中转目录（安卓是 `context.cacheDir`，探针是工作目录下的 `tmp`）
 * @param enrollSelf App 自身免密登记（A3-5）；返回 false 只记日志，不影响服务启动
 */
class ServerController(
    private val configFile: File,
    private val tempDir: File,
    private val downloads: DownloadStore,
    private val devices: DeviceRepository,
    private val messages: MessageStore,
    private val assets: WebAssets,
    private val favicon: ByteArray?,
    private val version: String = AppInfo.VERSION,
    private val enrollSelf: (port: Int, did: String, password: String) -> Boolean = SelfEnroll::unlock,
    private val log: (String) -> Unit = { System.err.println(it) },
) : AutoCloseable {

    private val lock = Any()

    private val configStore = AppConfigStore(configFile)

    private var server: ShareServer? = null

    private var config: AppConfig = configStore.load()

    /** App 自身的设备指纹（A3-5）；由外壳在启动前注入，空串表示不登记 */
    @Volatile
    private var selfDid: String = ""

    fun config(): AppConfig = synchronized(lock) { config }

    fun isRunning(): Boolean = synchronized(lock) { server?.isRunning() == true }

    /** 实际监听端口；未运行时为 0 */
    fun port(): Int = synchronized(lock) { server?.port ?: 0 }

    /** 通知栏用：全设备在途传输数 */
    fun activeTransfers(): Int = synchronized(lock) { server?.activeTransferCount() ?: 0 }

    fun setSelfDid(did: String) {
        selfDid = did
    }

    /** 保存配置并热更新到运行中的服务（限速、打包模式、密码）；返回错误文案，null 表示成功 */
    fun save(next: AppConfig): String? {
        val invalid = next.validate()
        if (invalid != null) return invalid
        var wasRunning = false
        val failure = synchronized(lock) {
            configStore.save(next)
            config = next
            wasRunning = server != null
            server?.applyHot(next)
        }
        // 改密码后旧登记失效，运行中要立即给自身重新登记（与 PC 的「设置密码」即时生效一致）
        if (failure == null && wasRunning) enroll()
        return failure
    }

    /**
     * 启动服务；返回错误文案，null 表示已进入运行状态。
     *
     * 校验顺序照 PC：先看目录非空，再看端口；目录不存在不拦（Go 的 `http.Dir` 会自然 404），
     * 但上传目录一旦填了就必须是目录，否则上传会静默失败。
     */
    fun start(next: AppConfig = config()): String? {
        val invalid = next.validate()
        if (invalid != null) return invalid
        if (next.directory.isEmpty()) return MSG_NEED_DIR
        val viewDir = File(next.directory)
        val uploadDir = if (next.uploadDirectory.isEmpty()) null else File(next.uploadDirectory)
        if (uploadDir != null && !uploadDir.isDirectory) return "上传目录不存在：${next.uploadDirectory}"
        val port = parsePort(next.port) ?: return portError(next.port)

        synchronized(lock) {
            if (server != null) return "服务已在运行中"
            val instance = try {
                ShareServer(
                    viewDir = viewDir,
                    uploadDir = uploadDir,
                    tempDir = tempDir,
                    version = version,
                    downloads = downloads,
                    devices = devices,
                    messages = messages,
                    assets = assets,
                    favicon = favicon,
                )
            } catch (e: Exception) {
                return "启动服务失败: ${e.message}"
            }
            val hot = instance.applyHot(next)
            if (hot != null) {
                instance.stop()
                return hot
            }
            val failure = try {
                instance.start(port)
                null
            } catch (e: Exception) {
                e.message ?: "启动服务失败"
            }
            if (failure != null) {
                instance.stop()
                return failure
            }
            server = instance
            config = next
            // PC 在 startService 成功后就落盘（actions.go）；写失败只记日志，不影响服务本身
            try {
                configStore.save(next)
            } catch (e: Exception) {
                log("保存配置失败: ${e.message}")
            }
        }
        enroll()
        return null
    }

    /** 停止服务并释放端口；空闲状态下调用无副作用 */
    fun stop() {
        synchronized(lock) {
            val current = server ?: return
            server = null
            current.stop()
        }
    }

    /** 目录或端口变更：先停后起，失败时停在「未运行」，与 PC 的 `restartWith` 一致 */
    fun restart(next: AppConfig = config()): String? {
        stop()
        return start(next)
    }

    override fun close() = stop()

    /**
     * A3-5：服务起来后用配置里的明文密码为自身 did 登记，避免 WebView 卡在门禁页。
     *
     * 密码为空、did 非法（未注入或不是 8–64 位小写十六进制）时直接跳过；登记失败只打日志，
     * 不影响服务本身 —— 用户在密码页手输一次即可，不能因为免密失败就让共享不可用。
     *
     * 模拟器实测（K-58）：`start`/`save` 都在主线程上调用，这里的 HTTP 会直接抛
     * `android.os.NetworkOnMainThreadException`（该异常没有 message，日志只剩一个 `null`），
     * 免密登记从未成功过。所以登记固定放到守护线程里做，结果只影响日志，不阻塞面板。
     */
    private fun enroll() {
        val did = selfDid
        val plain = config().password
        if (plain.isEmpty() || !DeviceRules.validId(did)) return
        val port = port()
        if (port <= 0) return
        val worker = Thread({
            val ok = try {
                enrollSelf(port, did, plain)
            } catch (e: Exception) {
                log("自身免密登记失败: $e")
                false
            }
            if (!ok) log("自身免密登记失败: 门禁未接受该设备，请在密码页手动解锁")
        }, "self-enroll")
        worker.isDaemon = true
        worker.start()
    }

    private fun portError(text: String): String =
        if (text.isEmpty()) "端口不能为空：请输入 1-65535 的数字" else "端口 \"$text\" 非法：仅允许 1-65535 的数字"

    private fun parsePort(text: String): Int? {
        val port = text.toIntOrNull() ?: return null
        return if (port in 1..65535) port else null
    }

    private companion object {
        const val MSG_NEED_DIR = "请先选择查看目录"
    }
}

/**
 * 把配置热更新到运行中的服务：密码先归一成哈希（明文优先，兼容只存了明文的旧配置），
 * 再更新限速与打包模式。返回第一条错误文案，null 表示全部生效。
 */
private fun ShareServer.applyHot(config: AppConfig): String? {
    val hash = if (config.passwordHash.isNotEmpty()) config.passwordHash else hashAccessPassword(config.password)
    setPasswordHash(hash)
    val invalid = setBandwidthLimits(config.bandwidth)
    if (invalid != null) return invalid
    setZipMode(config.zipMode)
    return null
}
