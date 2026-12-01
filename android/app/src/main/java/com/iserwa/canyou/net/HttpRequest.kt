package com.iserwa.canyou.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 一个已解析完成的请求。字段集合与 Go 的 `*http.Request` 中被本项目用到的部分一一对应。
 *
 * 头部名一律以小写保存（与 `net/http` 的 `textproto` 行为一致），取值时传什么大小写都行。
 */
class HttpRequest internal constructor(
    val method: String,
    val target: String,
    val version: String,
    internal val headerMap: Map<String, List<String>>,
) {

    /** 请求体：chunked 或按 Content-Length 截断；无实体时读到立即返回 -1 */
    internal var body: InputStream = ByteArray(0).inputStream()

    /**
     * 客户端地址，形如 `1.2.3.4:5678`，对应 Go 的 `r.RemoteAddr`。
     * 限速按 IP 分桶与 `device.PeerIP` 都靠它；由 [HttpServer] 在接连接时填。
     */
    internal var remoteAddr: String = ""

    internal var transferEncoding: String = ""
    internal var contentLength: Long = -1
    internal var keepAlive: Boolean = false

    /**
     * 客户端是否已断开（写响应时抛 IOException，或连接被对端关掉）。
     * 对应 Go 的 `request.Context().Err() != nil`：下载记账据此把记录写成 aborted。
     */
    internal var aborted: Boolean = false

    fun header(name: String): String? = headerMap[name.lowercase(Locale.ROOT)]?.firstOrNull()

    /** 同名多值原样取出，WebSocket 的 `tokenListContainsValue` 要遍历整个列表 */
    fun values(name: String): List<String>? = headerMap[name.lowercase(Locale.ROOT)]

    /**
     * 取同名查询参数的**第一个**值，与 Go 的 `r.URL.Query().Get` 一致。
     *
     * 探针里的 HttpLite 取的是最后一个，那是 A0-2 阶段的已知偏差（STATUS.md K-13）；
     * 真实 Go 服务端遇到 `?a=1&a=2` 会回 1，这里必须对齐。
     */
    fun queryParam(name: String): String? = queryValues(name).firstOrNull()

    /**
     * 取同名查询参数的全部值（按出现顺序），对应 Go 的 `r.URL.Query()[name]`。
     * 门禁用它的「从后往前取最后一个合法 did」。
     *
     * 与 `net/url.ParseQuery` 逐条对齐：没有 `=` 的键值对值是空串、含 `;` 的整对跳过
     * （Go 1.17 起 `;` 不再是分隔符）、转义非法的整对跳过而不是整体失败。
     */
    fun queryValues(name: String): List<String> {
        val q = target.indexOf('?')
        if (q < 0) return emptyList()
        val values = ArrayList<String>(2)
        for (pair in target.substring(q + 1).split("&")) {
            if (pair.isEmpty() || pair.contains(';')) continue
            val eq = pair.indexOf('=')
            val key = strictDecode(if (eq < 0) pair else pair.substring(0, eq)) ?: continue
            if (key != name) continue
            values.add(strictDecode(if (eq < 0) "" else pair.substring(eq + 1)) ?: continue)
        }
        return values
    }

    /** 未解码的路径部分，Go 的 `r.URL.EscapedPath()` 的常见形态 */
    fun path(): String {
        val q = target.indexOf('?')
        return if (q < 0) target else target.substring(0, q)
    }

    /** 未解码的查询串，Go 的 `r.URL.RawQuery` */
    fun rawQuery(): String {
        val q = target.indexOf('?')
        return if (q < 0) "" else target.substring(q + 1)
    }

    /**
     * Go 的 `r.URL.Path`：百分号转义按 UTF-8 解回，路径里的 `+` 不是空格。
     * 非法转义按字面保留（Go 在更早的阶段就 400 了，这里不重复拒绝）。
     */
    fun decodedPath(): String {
        val raw = path()
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val b = hexByte(raw, i)
                if (b >= 0) {
                    out.write(b)
                    i += 3
                    continue
                }
            }
            out.write(c.toString().toByteArray(StandardCharsets.ISO_8859_1)[0].toInt())
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    companion object {

        /** 解析阶段就失败时用来写 400，net/http 此时也没有真实请求可用 */
        internal fun synthetic(): HttpRequest =
            HttpRequest("GET", "/", "HTTP/1.1", emptyMap())

        /** 查询串解码：`%xx` 按字节还原，`+` 是空格（Go 的 `url.QueryUnescape`） */
        internal fun urlDecode(s: String): String {
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length) {
                    val b = hexByte(s, i)
                    if (b >= 0) {
                        out.write(b)
                        i += 3
                        continue
                    }
                }
                if (c == '+') {
                    out.write(' '.code)
                } else {
                    val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
                    out.write(bytes, 0, bytes.size)
                }
                i++
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }

        /** 转义非法的键值对整对丢弃（Go 的 ParseQuery 同样只在意转义本身，不校验 UTF-8） */
        private fun strictDecode(s: String): String? {
            var i = 0
            while (i < s.length) {
                if (s[i] == '%') {
                    if (i + 2 >= s.length || hexByte(s, i) < 0) return null
                    i += 3
                    continue
                }
                i++
            }
            return urlDecode(s)
        }

        private fun hexByte(s: String, at: Int): Int {
            val hi = Character.digit(s[at + 1], 16)
            val lo = Character.digit(s[at + 2], 16)
            return if (hi < 0 || lo < 0) -1 else (hi shl 4) or lo
        }
    }
}
