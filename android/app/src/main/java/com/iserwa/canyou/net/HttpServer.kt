package com.iserwa.canyou.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自写最小 HTTP/1.1 服务端：守住 accept 循环、报文解析、成帧与 keep-alive。
 *
 * 不是 `net/http` 的完整替代，只覆盖本项目的用量；形状与判定顺序照抄
 * `tools/probe/java/HttpLite.java`（A0-2 已与 Go 逐字节对上 54 条报文）。
 *
 * 必须自己守住的安全边界（Go 的 net/http 白捡的，这里一个都不能省）：
 *   - 请求行/头部长度与条数上限，防内存放大；
 *   - Content-Length 非数字/负数 → 400；Transfer-Encoding 未知编码 → 400 并断连；
 *   - 响应体超长或不足 → 直接断连，不把不一致的成帧留给客户端猜。
 */
class HttpServer(
    port: Int,
    private val handler: Handler,
    host: String = "0.0.0.0",
    backlog: Int = 64,
) : AutoCloseable {

    fun interface Handler {
        fun handle(request: HttpRequest, response: HttpResponse)
    }

    private val listener = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(host, port), backlog)
    }

    private val pool: ExecutorService = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "canyou-http").apply { isDaemon = true }
    }

    private val acceptor = Thread({ acceptLoop() }, "canyou-accept").apply { isDaemon = true }

    private val liveConnections = AtomicInteger()
    private var started = false

    /** 实际绑定的端口（`port` 传 0 时由内核分配，测试用） */
    val port: Int get() = listener.localPort

    val connections: Int get() = liveConnections.get()

    fun start(): HttpServer {
        if (!started) {
            started = true
            acceptor.start()
        }
        return this
    }

    override fun close() {
        try {
            listener.close()
        } catch (e: IOException) {
            // 关闭即止
        }
        pool.shutdownNow()
    }

    private fun acceptLoop() {
        while (!listener.isClosed) {
            try {
                val socket = listener.accept()
                liveConnections.incrementAndGet()
                pool.execute { serve(socket) }
            } catch (e: IOException) {
                return // listener 已关闭
            }
        }
    }

    /** 一条连接上顺序处理多个请求，直到 keep-alive 结束或出错 */
    private fun serve(socket: Socket) {
        // 接管（hijack）后的连接归处理器所有，与 net/http 一致：这里不能替它关
        var handedOff = false
        try {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val raw = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val out = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
            while (true) {
                val request = try {
                    HttpParser.readRequest(raw)
                } catch (e: ProtocolException) {
                    // net/http 在解析阶段失败的响应没有 Date、没有 Content-Length，
                    // 实体就是状态行文本本身，靠断连收尾
                    writeBadRequest(out, raw, socket, e)
                    out.flush()
                    return
                } ?: return

                request.remoteAddr = remoteAddress(socket)
                val response = HttpResponse(out, request, raw, socket)
                val keepAlive = request.keepAlive
                try {
                    handler.handle(request, response)
                } catch (e: ProtocolException) {
                    // 处理器里才发现报文不合法，同样按 net/http 的裸 400 收尾
                    writeBadRequest(out, raw, socket, e, response)
                } catch (e: Exception) {
                    if (!response.committed) {
                        response.status = 500
                        response.header("Content-Type", "text/plain; charset=utf-8")
                        response.write("internal error: ${e.message}".toByteArray(StandardCharsets.UTF_8))
                    }
                    // 写响应失败说明对端已经走了，对应 Go 里 request.Context() 被取消
                    if (e is IOException) request.aborted = true
                }
                // Go 在落头之前就决定要不要保持连接：请求体剩得太多（>256 KiB）就直接发
                // `Connection: close`，不等写完响应再断（server.go 的 unreadDataSize 分支）
                if (!response.committed && !response.hijacked && tooMuchUnread(request)) {
                    response.closeAfter = true
                }
                response.finish()
                if (response.hijacked) {
                    // 已升级成别的协议（WebSocket），成帧与关闭都交给它自己
                    out.flush()
                    handedOff = true
                    return
                }
                if (response.abort) {
                    // 复刻 net/http：处理器提前返回且不读尽请求体时，内核接收缓冲里留着未读数据，
                    // close 会触发 RST，客户端可能连刚发出的响应都收不到（见 K-19）
                    out.flush()
                    socket.setSoLinger(true, 0)
                    return
                }
                // 先把响应刷出去，再排空请求体：排空失败（声明 2 GB 却一个字节没发、超限）时
                // 响应已经完整送达，直接断连即可，与 net/http 的观感一致（K-33）
                out.flush()
                val drained = drain(request)
                if (!keepAlive || response.closeAfter || !drained) return
            }
        } catch (e: IOException) {
            // 客户端断连、超时都属正常收尾
        } finally {
            if (!handedOff) {
                try {
                    socket.close()
                } catch (e: IOException) {
                    // 收尾关不掉就算了
                }
            }
        }
    }

    /**
     * 请求体未被处理器读尽时必须排空，否则残字节会被当成下一个请求。
     * 与 Go 一样只肯读 [MAX_POST_HANDLER_READ] 字节，读不完就断连；返回是否已排空。
     */
    private fun drain(request: HttpRequest): Boolean = try {
        when (val body = request.body) {
            is LimitedStream -> body.drain(MAX_POST_HANDLER_READ)
            is ChunkedStream -> body.drain(MAX_POST_HANDLER_READ)
            else -> true
        }
    } catch (e: IOException) {
        false
    }

    /** Go 的 `r.RemoteAddr` 形态：`1.2.3.4:5678` */
    private fun remoteAddress(socket: Socket): String {
        val address = socket.remoteSocketAddress
        return if (address is InetSocketAddress) {
            val host = address.address?.hostAddress ?: ""
            if (host.contains(':')) "[$host]:${address.port}" else "$host:${address.port}"
        } else {
            address?.toString() ?: ""
        }
    }

    private fun writeBadRequest(
        out: OutputStream,
        raw: BufferedInputStream,
        socket: Socket,
        error: ProtocolException,
        response: HttpResponse? = null,
    ) {
        val target = response ?: HttpResponse(out, HttpRequest.synthetic(), raw, socket)
        val reason = error.reason?.let { "Bad Request: $it" } ?: "Bad Request"
        target.status = 400
        target.reason(reason)
        target.header("Content-Type", "text/plain; charset=utf-8")
        target.closeAfter = true
        target.writeCloseDelimited("400 $reason".toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        /** 空闲连接的整体读超时；升级成 WebSocket 后由 `hijack()` 清零 */
        const val SOCKET_TIMEOUT_MS = 20_000

        /** Go 的 `maxPostHandlerReadBytes`：处理器未读尽的请求体最多代排这么多 */
        const val MAX_POST_HANDLER_READ = 256 * 1024
    }
}

/**
 * 未读请求体是否已超过【代排上限】——超过就无法对齐下一条请求，只能断连。
 * 等同 Go `unreadDataSizeLocked() > maxPostHandlerReadBytes`；它是在落响应头**之前**判定的，
 * 所以声明 2 GB 却一个字节不发时，413 也会带 `Connection: close`。
 * 服务端与 A2-8 对拍探针共用这一条规则。
 */
internal fun tooMuchUnread(request: HttpRequest): Boolean {
    val body = request.body
    return body is LimitedStream && body.remaining() > HttpServer.MAX_POST_HANDLER_READ
}
