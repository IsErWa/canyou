package com.iserwa.canyou.net

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.TreeMap

/**
 * 一次请求对应的响应，是 `net/http` 的 `ResponseWriter` 用量的最小子集。
 *
 * 与 Go 一致的几条硬规则（STATUS.md K-15/K-16）：
 *   - 头部按名字排序输出，`Date` 由这里补，`Content-Length` 由成帧决定，两者都会被覆盖；
 *   - 1xx/204/304 禁止实体也不带 `Content-Length`，HEAD 无实体但带真实长度；
 *   - 未知长度在 HTTP/1.1 上用 chunked，在 1.0 上只能靠断连收尾。
 */
class HttpResponse internal constructor(
    private val out: OutputStream,
    private val request: HttpRequest,
    internal val rawInput: InputStream,
    internal val socket: Socket,
) {

    private val headers = TreeMap<String, String>()

    /** 状态码，默认 200；发出响应头之后再改无效（与 net/http 的 WriteHeader 语义一致） */
    var status: Int = 200

    var closeAfter: Boolean = false

    /** 已写出响应头 */
    var committed: Boolean = false
        private set

    /** 已把裸流交给上层协议（WebSocket），后续成帧与关闭都归它 */
    var hijacked: Boolean = false
        private set

    /** 写完响应就以 RST 结束，不排空请求体；只用于复刻 net/http 的提前断连 */
    internal var abort: Boolean = false
        private set

    private var reasonOverride: String? = null
    private var framing: Framing? = null

    /** 覆盖状态行原因短语：协议错误时 Go 会写 "400 Bad Request: invalid header name" */
    fun reason(text: String) {
        reasonOverride = text
    }

    /** value 为 null 时删除该头 */
    fun header(name: String, value: String?) {
        val key = name.lowercase(Locale.ROOT)
        if (value == null) headers.remove(key) else headers[key] = value
    }

    fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]

    /** 响应写完后立刻断连，不排空请求体 */
    fun abortAfter() {
        abort = true
        closeAfter = true
    }

    /**
     * 101 升级：把裸流交给上层协议。必须在写出响应头之前调用；
     * 调用后这里不再写头部、不再排空请求体、不再记账。
     */
    fun hijack(): Hijack {
        if (committed) throw IOException("响应已发出，无法升级")
        committed = true
        hijacked = true
        framing = Framing.none()
        // net/http 的 Hijack 会清掉连接上的 deadline：升级后的超时归上层自己定
        // （WebSocket 靠 ping/pong 保活，不能让 20 秒的读超时把会话掩掉）
        socket.soTimeout = 0
        return Hijack(rawInput, out, socket)
    }

    /** 只写头部不写实体：304/204 与 HEAD 走这里 */
    fun writeHeadersOnly() {
        commit(0, true)
    }

    /**
     * 确认无实体但按声明长度发 `Content-Length`：HEAD 要带真实长度，
     * 301/412 这类空实体响应在 Go 里也是 `Content-Length: 0`。
     */
    fun writeNoBody(declaredLength: Long) {
        commit(declaredLength, true)
    }

    /** 既不声明长度也不分块：只能靠断连收尾，net/http 的协议错误就发成这样 */
    fun writeCloseDelimited(data: ByteArray) {
        commit(-2, false)
        framing?.stream()?.write(data)
    }

    /** 响应体输出流：声明了长度就按长度对账，未知长度按版本选 chunked 或断连 */
    fun body(): OutputStream {
        val cl = headers["content-length"]
        if (cl != null) {
            val n = cl.toLong() // 声明了却写不出数字是调用方的错，直接抛给 500 路径
            commit(n, false)
            return framing!!.limit(n)
        }
        val chunked = request.version == "HTTP/1.1" && !noBody(request.method, status)
        commit(if (chunked) -1 else -2, false)
        return framing!!.stream()
    }

    fun write(data: ByteArray) {
        body().write(data)
    }

    /** 写出响应头（若尚未写）并结束成帧 */
    fun finish() {
        if (!committed) commit(0, false)
        framing?.end()
    }

    private fun commit(declared: Long, suppressBody: Boolean) {
        if (committed) return
        committed = true
        // 1xx/204/304 本身禁止实体，不得带 Content-Length；HEAD 虽无实体但要带真实长度
        val statusNoBody = status < 200 || status == 204 || status == 304
        val noBody = suppressBody || statusNoBody || request.method == "HEAD"

        val head = StringBuilder()
        head.append(request.version).append(' ').append(status).append(' ')
            .append(reasonOverride ?: HttpStatus.reason(status)).append("\r\n")
        if (!headers.containsKey("date")) {
            head.append("Date: ").append(HttpProto.httpDate(System.currentTimeMillis())).append("\r\n")
        }
        if (declared >= 0 && !statusNoBody) {
            head.append("Content-Length: ").append(declared).append("\r\n")
        } else if (declared == -1L && !statusNoBody && request.version == "HTTP/1.1") {
            head.append("Transfer-Encoding: chunked\r\n")
        }
        for ((name, value) in headers) {
            if (name == "date" || name == "content-length" || name == "connection") continue
            head.append(HttpProto.canonicalHeader(name)).append(": ").append(value).append("\r\n")
        }
        if (!request.keepAlive || closeAfter) {
            head.append("Connection: close\r\n")
            closeAfter = true
        } else if (headers.isNotEmpty()) {
            val keepAlive = headers["connection"]
            if (keepAlive != null) head.append("Connection: ").append(keepAlive).append("\r\n")
        }
        head.append("\r\n")

        out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))

        framing = when {
            noBody -> Framing.none()
            declared == -1L && request.version == "HTTP/1.1" -> Framing.chunked(out)
            declared == -1L || declared == -2L -> {
                // HTTP/1.0 无法分块、或调用方明确要求断连收尾
                closeAfter = true
                Framing.passthrough(out)
            }
            // 已声明 Content-Length，原样下发（由 Counting 对账）
            else -> Framing.passthrough(out)
        }
    }

    companion object {
        fun noBody(method: String, status: Int): Boolean =
            method == "HEAD" || status < 200 || status == 204 || status == 304
    }
}

/** 升级后接管连接的句柄，对应 `http.Hijacker` */
class Hijack internal constructor(
    val input: InputStream,
    val output: OutputStream,
    val socket: Socket,
)
