package com.iserwa.canyou.chat

import com.iserwa.canyou.api.httpError
import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.HttpStatus
import com.iserwa.canyou.store.DeviceRepository
import com.iserwa.canyou.store.MessageStore
import com.iserwa.canyou.ws.WsConn
import com.iserwa.canyou.ws.WsProtocol
import java.io.IOException
import java.security.SecureRandom

/**
 * A2-13：`chat.Manager` 的移植 —— 聊天室的开关与 `/ws/chat` 的升级入口。
 *
 * 锁的口径与 Go 一致：开启、关闭、握手串行执行，关闭时不会遗留刚握完手的连接。
 * 与 PC 的差别只在存储的来路：PC 自行打开库文件，这里由外部传入「开库工厂」，
 * 让 A3 的前台服务决定库文件位置，探针则注入内存实现。
 */
class ChatManager(
    private val devices: DeviceRepository,
    private val openStore: () -> MessageStore,
) {

    private val mu = Any()

    private var room: ChatRoom? = null

    fun enabled(): Boolean = synchronized(mu) { room != null }

    /** 失败直接抛出（开库/迁移失败），由服务启动流程决定是否继续 */
    fun enable() {
        synchronized(mu) {
            if (room != null) return
            room = ChatRoom(openStore(), devices).also { it.start() }
        }
    }

    fun disable() {
        synchronized(mu) {
            val current = room ?: return
            room = null
            current.shutdown()
        }
    }

    /**
     * `/ws/chat` 的处理器。顺序照 `chat.go` 的 `ServeWebSocket`：
     * 先算身份（随机 id → 合法 `?id=` → 门禁权威名 → `?name=` → IP 尾号），
     * 再做 gorilla 的握手校验；被拒时写 400/403/405 + `Sec-Websocket-Version: 13`，
     * 通过则裸写 101、把连接交给 [WsConn]。
     */
    fun serveWebSocket(request: HttpRequest, response: HttpResponse) {
        response.header("Cache-Control", "no-store")
        if (request.method != "GET") {
            httpError(response, 405, "消息连接仅支持 GET")
            return
        }
        synchronized(mu) {
            val current = room
            if (current == null) {
                httpError(response, 403, "主程序尚未打开消息")
                return
            }
            val raw = ByteArray(12)
            try {
                SecureRandom().nextBytes(raw)
            } catch (e: Exception) {
                httpError(response, 500, "无法创建连接标识")
                return
            }
            var clientId = hex(raw)
            val provided = request.queryParam("id") ?: ""
            // 客户端带来合法的设备指纹时优先沿用，同一设备重连后身份不再变化
            if (DeviceRules.validId(provided)) clientId = provided
            // 设备名由后台下发：优先取门禁名单登记的权威名，其次兼容 URL 的 name 参数，最后按 IP 尾号兜底
            var name = ""
            if (DeviceRules.validId(provided)) name = current.deviceName(provided)
            if (!DeviceRules.validName(name)) name = DeviceRules.trimSpace(request.queryParam("name") ?: "")
            if (!DeviceRules.validName(name)) name = DeviceRules.withIpTail("设备", request.remoteAddr)
            // 设备序号与预设底色取门禁名单；未登记时序号 0、底色 0
            // （PC 的 `deviceColor := -1` 会被 `DeviceMeta` 的零值覆盖，以实际线行为为准）
            var deviceNo = 0L
            var color = 0
            if (DeviceRules.validId(clientId)) {
                val meta = current.deviceMeta(clientId)
                deviceNo = meta.first
                color = meta.second
            }

            val status = WsProtocol.handshakeStatus(request)
            if (status != null) {
                // gorilla 的 returnError 在所有拒绝分支都会带上这一行
                response.header("Sec-Websocket-Version", "13")
                httpError(response, status, HttpStatus.reason(status))
                return
            }

            val hijack = try {
                response.hijack()
            } catch (e: IOException) {
                return // 响应已经发出，无法升级
            }
            hijack.output.write(WsProtocol.acceptResponse(request.header("sec-websocket-key") ?: ""))
            hijack.output.flush()
            // net/http 的 Hijack 会清掉 deadline；升级后由聊天自己的读超时接管
            hijack.socket.soTimeout = ChatClient.READ_DEADLINE_MS

            val conn = WsConn(hijack.input, hijack.output)
            conn.readLimit = WsProtocol.READ_LIMIT.toLong()
            val client = ChatClient(
                room = current,
                conn = conn,
                socket = hijack.socket,
                id = clientId,
                name = name,
                ip = DeviceRules.peerIp(request.remoteAddr),
                deviceNo = deviceNo,
                colorIndex = color,
            )
            if (!current.join(client)) {
                client.stop(WsProtocol.CLOSE_TRY_AGAIN_LATER, "聊天室暂不可用")
                return
            }
            current.pumpsStarted(2)
            Thread({ client.writePump() }, "canyou-chat-w").apply { isDaemon = true }.start()
            Thread({ client.readPump() }, "canyou-chat-r").apply { isDaemon = true }.start()
        }
    }

    private fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val value = b.toInt() and 0xFF
            out.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return out.toString()
    }

    companion object {
        private const val HEX = "0123456789abcdef"
    }
}
