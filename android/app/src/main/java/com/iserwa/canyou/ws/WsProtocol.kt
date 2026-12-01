package com.iserwa.canyou.ws

import com.iserwa.canyou.net.HttpRequest
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/**
 * RFC6455 的常量与握手判定。
 *
 * 判定细节（错误文本、1002/1009 的触发顺序、close 回声规则）必须照抄 gorilla v1.5.3，
 * 因为 PC 版用的就是它，差异会表现成「PC 能忍、安卓断线」。完整清单见 STATUS.md K-20；
 * 帧层在 [WsConn]，这里只放不碰连接的纯函数。
 */
internal object WsProtocol {

    /** gorilla 的握手魔术串 */
    const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    // 帧类型
    const val OP_CONTINUATION = 0x0
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA

    // 关闭码
    const val CLOSE_NORMAL = 1000
    const val CLOSE_GOING_AWAY = 1001
    const val CLOSE_PROTOCOL = 1002
    const val CLOSE_BAD_DATA = 1003
    const val CLOSE_NO_STATUS = 1005
    const val CLOSE_ABNORMAL = 1006
    const val CLOSE_BAD_PAYLOAD = 1007
    const val CLOSE_POLICY = 1008
    const val CLOSE_TOO_BIG = 1009
    const val CLOSE_EXTENSION = 1010
    const val CLOSE_INTERNAL = 1011
    const val CLOSE_RESTART = 1012

    /** `internal/chat/chat.go` 的 `CloseTryAgainLater`：服务重启/房间不可用时主动断开，前端据此重连 */
    const val CLOSE_TRY_AGAIN_LATER = 1013

    /** gorilla 的 `maxControlFramePayloadSize`：控制帧载荷上限，也是协议错误说明文本的截断长度 */
    const val MAX_CONTROL_PAYLOAD = 125

    /** `chat.go` 的 `SetReadLimit(16 * 1024)`：单条消息累计上限，超限回 1009 */
    const val READ_LIMIT = 16 * 1024

    /** `Sec-WebSocket-Accept = base64(SHA-1(key + GUID))` */
    fun acceptKey(key: String): String {
        val sum = MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(StandardCharsets.US_ASCII))
        return Base64.getEncoder().encodeToString(sum)
    }

    /** gorilla 的 `isValidChallengeKey`：非空、合法标准 base64、解码后 16 字节 */
    fun isValidChallengeKey(key: String?): Boolean {
        if (key.isNullOrEmpty()) return false
        return try {
            Base64.getDecoder().decode(key).size == 16
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /** gorilla 的 `validReceivedCloseCodes` 加 3000..4999 私有区间 */
    fun isValidReceivedCloseCode(code: Int): Boolean = when (code) {
        CLOSE_NORMAL, CLOSE_GOING_AWAY, CLOSE_PROTOCOL, CLOSE_BAD_DATA, CLOSE_BAD_PAYLOAD,
        CLOSE_POLICY, CLOSE_TOO_BIG, CLOSE_EXTENSION, CLOSE_INTERNAL, CLOSE_RESTART,
        CLOSE_TRY_AGAIN_LATER -> true
        // 1004 保留、1005/1006/1015 只能出现在本地，收到就是非法
        else -> code in 3000..4999
    }

    /** 严格 UTF-8：拒绝过长编码、代理区、大于 U+10FFFF（对齐 Go 的 `utf8.Valid`） */
    fun isValidUtf8(bytes: ByteArray, offset: Int, length: Int): Boolean {
        var i = offset
        val end = offset + length
        while (i < end) {
            val x = bytes[i++].toInt() and 0xFF
            var extra: Int
            var cp: Int
            when {
                x < 0x80 -> continue
                x in 0xC2..0xDF -> {
                    extra = 1
                    cp = x and 0x1F
                }

                x in 0xE0..0xEF -> {
                    extra = 2
                    cp = x and 0x0F
                }

                x in 0xF0..0xF4 -> {
                    extra = 3
                    cp = x and 0x07
                }

                else -> return false
            }
            if (i + extra > end) return false
            for (k in 0 until extra) {
                val c = bytes[i++].toInt() and 0xFF
                if (c < 0x80 || c > 0xBF) return false
                cp = (cp shl 6) or (c and 0x3F)
            }
            if (extra == 1 && cp < 0x80) return false
            if (extra == 2 && cp < 0x800) return false
            if (extra == 3 && cp < 0x10000) return false
            if (cp > 0x10FFFF || cp in 0xD800..0xDFFF) return false
        }
        return true
    }

    /** gorilla 的 `FormatCloseMessage`：1005 是「没有状态码」的占位值，只能发空载荷 */
    fun formatClose(code: Int, reason: String?): ByteArray {
        if (code == CLOSE_NO_STATUS) return ByteArray(0)
        val text = (reason ?: "").toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(2 + text.size)
        out[0] = (code shr 8).toByte()
        out[1] = code.toByte()
        System.arraycopy(text, 0, out, 2, text.size)
        return out
    }

    /** 升级成功的 101 响应：gorilla 直接裸写，只有 4 行，没有 Date 也没有 Cache-Control */
    fun acceptResponse(key: String): ByteArray =
        ("HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: " + acceptKey(key) + "\r\n\r\n")
            .toByteArray(StandardCharsets.ISO_8859_1)

    /**
     * gorilla `Upgrader.Upgrade` 的校验顺序，返回需要回绝的状态码；null 表示可以升级。
     * 实体文本由调用方用 `httpError` 写（gorilla 用的是 `StatusText`）。
     */
    fun handshakeStatus(request: HttpRequest): Int? {
        if (!tokenListContains(request.values("connection"), "upgrade")) return 400
        if (!tokenListContains(request.values("upgrade"), "websocket")) return 400
        if (request.method != "GET") return 405
        if (!tokenListContains(request.values("sec-websocket-version"), "13")) return 400
        if (!sameOrigin(request)) return 403
        if (!isValidChallengeKey(request.header("sec-websocket-key"))) return 400
        return null
    }

    /**
     * `chat.go` 的 `chatSameOrigin`：Origin 必须与 Host 同源（本服务只有明文 http），
     * 且不得带 userinfo、path、query、fragment；Origin 缺失同样判 false。
     *
     * 这里不复刻 `url.Parse` 的全部容错，只守住浏览器会发出来的形态：
     * `http://host[:port]`（IPv6 字面量带方括号）。
     */
    fun sameOrigin(request: HttpRequest): Boolean {
        val origin = request.header("origin") ?: return false
        val schemeEnd = origin.indexOf("://")
        if (schemeEnd <= 0) return false
        val scheme = origin.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (scheme != "http") return false // 明文服务：r.TLS == nil
        var rest = origin.substring(schemeEnd + 3)
        if (rest.isEmpty()) return false
        if (rest.any { it == '/' || it == '?' || it == '#' || it == '@' }) return false
        // 端口必须是数字（Go 的 url.Parse 对非法端口直接报错）；IPv6 字面量先剥方括号
        if (rest.startsWith("[")) {
            val end = rest.indexOf(']')
            if (end < 0) return false
            val tail = rest.substring(end + 1)
            if (tail.isNotEmpty() && (tail[0] != ':' || !tail.substring(1).all { it in '0'..'9' })) return false
        } else {
            val colon = rest.lastIndexOf(':')
            if (colon >= 0) {
                if (!rest.substring(0, colon).none { it == ':' }) return false
                if (!rest.substring(colon + 1).all { it in '0'..'9' }) return false
            }
        }
        if (rest.endsWith(":")) rest = rest.dropLast(1) // url.Parse 允许空端口，Host 不会带
        val host = request.header("host") ?: return false
        return rest.equals(host, ignoreCase = true)
    }

    /**
     * gorilla 的 `tokenListContainsValue`：逐个头部值按逗号切分，跳过空白后比对 token。
     * 注意它只切 `,`，不像 RFC 那样处理引号——真实浏览器不会给出带引号的值。
     */
    fun tokenListContains(values: List<String>?, token: String): Boolean {
        if (values == null) return false
        for (value in values) {
            var rest = value
            while (true) {
                var i = 0
                while (i < rest.length && (rest[i] == ' ' || rest[i] == '\t' || rest[i] == '\r' || rest[i] == '\n')) i++
                rest = rest.substring(i)
                var end = 0
                while (end < rest.length && rest[end] != ',' && rest[end] != ' ' && rest[end] != '\t' &&
                    rest[end] != '\r' && rest[end] != '\n'
                ) {
                    end++
                }
                val found = rest.substring(0, end)
                rest = rest.substring(end)
                if (found.isEmpty()) {
                    if (rest.isEmpty()) break
                    rest = rest.substring(1)
                    continue
                }
                if (found.equals(token, ignoreCase = true)) return true
            }
        }
        return false
    }
}
