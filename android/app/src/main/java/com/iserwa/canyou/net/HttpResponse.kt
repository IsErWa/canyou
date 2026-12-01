package com.iserwa.canyou.net

import java.io.ByteArrayOutputStream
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
    sink: OutputStream,
    private val request: HttpRequest,
    internal val rawInput: InputStream,
    internal val socket: Socket,
) {

    /**
     * 写响应失败说明对端已经走了 —— 对应 Go 的 `request.Context().Err() != nil`。
     * 标志必须在 [HttpServer] 的 catch 之前就落到 request 上：`serveFile` 的
     * `finally` 里 `tracker.complete(...)` 读的就是它（K-67：否则中断的下载被记成 done）。
     */
    private val out: OutputStream = object : OutputStream() {
        override fun write(b: Int) = guard { sink.write(b) }

        override fun write(b: ByteArray, off: Int, len: Int) = guard { sink.write(b, off, len) }

        override fun flush() = guard { sink.flush() }

        private inline fun guard(block: () -> Unit) {
            try {
                block()
            } catch (e: IOException) {
                request.aborted = true
                throw e
            }
        }
    }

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

    /** 尚未提交的小实体缓冲；见 [body] 的 2048 字节能说明 */
    private var smallBody: SmallBody? = null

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

    /**
     * 响应体输出流：声明了长度就按长度对账；未声明时**先攒最多 2048 字节**。
     *
     * 后一条是 Go `net/http` 的真实行为：`response.w` 的 bufio 大小就是
     * `bufferBeforeChunkingSize = 2048`，处理器结束时若还没溢出，`chunkWriter` 会把总长度
     * 当作 `Content-Length` 写回去，只有超过 2048 字节才改走分块。不模拟这一条，
     * `/api/list`、`/upload` 这类小 JSON 响应会在 PC 端带 `Content-Length`、安卓端却分块（A2-8）。
     */
    fun body(): OutputStream {
        smallBody?.let { return it }
        if (committed) return framing!!.stream()
        val cl = headers["content-length"]
        if (cl != null) {
            val n = cl.toLong() // 声明了却写不出数字是调用方的错，直接抛给 500 路径
            commit(n, false)
            return framing!!.limit(n)
        }
        val buffered = SmallBody()
        smallBody = buffered
        return buffered
    }

    fun write(data: ByteArray) {
        body().write(data)
    }

    /**
     * 对应 `http.Flusher`：立刻提交响应头并把已缓冲的字节刷下线。
     *
     * Go 的 `FlushError` 就是「没写过头就先 `WriteHeader(200)`，再逼 chunkWriter 落头」：
     * 因为此时处理器尚未结束，`Content-Length` 不会被自动推导，未声明长度的响应从这一刻起
     * 就是分块。zip 的 deflate 模式靠它做到「先弹下载框、再边压边发」（A2-7）。
     */
    fun flush() {
        val pending = smallBody ?: SmallBody().also { smallBody = it }
        pending.forceFlush()
    }

    /** 写出响应头（若尚未写）并结束成帧；小实体在这里按实际字节数补 `Content-Length` */
    fun finish() {
        val pending = smallBody
        if (!committed) {
            if (pending == null) {
                commit(0, false)
            } else {
                val bytes = pending.buffered()
                // HEAD 无实体时 Go 也不写 Content-Length；有实体才把字节数回填
                commit(if (request.method == "HEAD" && bytes.isEmpty()) NO_LENGTH else bytes.size.toLong(), false)
                framing!!.stream().write(bytes)
            }
        }
        framing?.end()
    }

    /**
     * 攒满 [SMALL_BODY_LIMIT] 就提交响应头并转为分块（与 Go 的 bufio 溢出时机一致）；
     * 没攒满就把字节留着，由 [finish] 回填 `Content-Length`。
     */
    private inner class SmallBody : OutputStream() {

        private val buffer = ByteArrayOutputStream(256)
        private var spilled: OutputStream? = null

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            spilled?.let {
                it.write(b, off, len)
                return
            }
            if (buffer.size() + len > SMALL_BODY_LIMIT) {
                commit(-1, false)
                val sink = framing!!.stream()
                buffer.writeTo(sink)
                buffer.reset()
                spilled = sink
                sink.write(b, off, len)
                return
            }
            buffer.write(b, off, len)
        }

        override fun flush() {
            spilled?.flush()
        }

        /** 见 [HttpResponse.flush]：有声明长度就按声明提交，否则从分块开始 */
        fun forceFlush() {
            spilled?.let {
                it.flush()
                return
            }
            commit(headers["content-length"]?.toLong() ?: -1L, false)
            val sink = framing!!.stream()
            buffer.writeTo(sink)
            buffer.reset()
            spilled = sink
            sink.flush()
        }

        fun buffered(): ByteArray = buffer.toByteArray()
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
        } else if (declared == -1L && !noBody && request.version == "HTTP/1.1") {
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

        /** Go `net/http` 的 `bufferBeforeChunkingSize`：攒得下就不分块 */
        const val SMALL_BODY_LIMIT = 2048

        /** 既不声明长度也不分块：HEAD 且处理器一个字节都没写时 Go 的形态 */
        private const val NO_LENGTH = -3L
    }
}

/** 升级后接管连接的句柄，对应 `http.Hijacker` */
class Hijack internal constructor(
    val input: InputStream,
    val output: OutputStream,
    val socket: Socket,
)
