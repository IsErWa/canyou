package com.iserwa.canyou.net

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * `application/x-www-form-urlencoded` 表单，逐条对应 Go 的 `Request.ParseForm` / `FormValue`。
 *
 * 语义细节（照 `net/http/request.go` 与 `net/url/url.go`）：
 * - `r.Form` = **POST 体**的值在前，`URL.RawQuery` 的值追加在后；`FormValue(k)` 取第一个，
 *   所以同名参数以请求体为准；
 * - 只有 `POST`/`PUT`/`PATCH` 且媒体类型恰为 `application/x-www-form-urlencoded`（忽略参数）才读体；
 * - 体超过 10 MB 或转义非法会返回错误，处理器按 400 处理；
 * - 以 `;` 分隔键值对在 Go 1.17+ 视为错误，不是分隔符。
 */
class UrlEncodedForm private constructor(private val values: Map<String, List<String>>) {

    class Invalid : Exception()

    fun value(name: String): String? = values[name]?.firstOrNull()

    /** 对应 `r.Form["k"]`：同名多值按「体在前、查询串在后」的顺序 */
    fun all(name: String): List<String> = values[name] ?: emptyList()

    companion object {

        /** Go 的 `maxFormSize`：10 MB */
        private const val MAX_FORM_SIZE = 10 * 1024 * 1024

        fun parse(request: HttpRequest): UrlEncodedForm {
            val merged = LinkedHashMap<String, MutableList<String>>()
            if ((request.method == "POST" || request.method == "PUT" || request.method == "PATCH") &&
                mediaType(request.header("content-type")) == "application/x-www-form-urlencoded"
            ) {
                val body = readLimited(request.body)
                parseQuery(String(body, StandardCharsets.UTF_8)).forEach { (key, list) ->
                    merged.getOrPut(key) { ArrayList() }.addAll(list)
                }
            }
            val query = request.rawQuery()
            if (query.isNotEmpty()) {
                parseQuery(query).forEach { (key, list) ->
                    merged.getOrPut(key) { ArrayList() }.addAll(list)
                }
            }
            return UrlEncodedForm(merged)
        }

        /** 媒体类型：分号前、去空白、小写（`mime.ParseMediaType` 的宽松版） */
        private fun mediaType(header: String?): String {
            if (header == null) return ""
            val semi = header.indexOf(';')
            val head = if (semi < 0) header else header.substring(0, semi)
            return head.trim().lowercase(Locale.ROOT)
        }

        /** 对应 `io.LimitReader` + `http: POST too large` */
        private fun readLimited(input: java.io.InputStream): ByteArray {
            val out = ByteArrayOutputStream(1024)
            val buf = ByteArray(8 * 1024)
            var total = 0
            while (total <= MAX_FORM_SIZE) {
                val want = minOf(buf.size, MAX_FORM_SIZE + 1 - total)
                val n = input.read(buf, 0, want)
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            if (total > MAX_FORM_SIZE) throw Invalid()
            return out.toByteArray()
        }

        /**
         * `url.ParseQuery`：`&` 分段，第一个 `=` 前后分别是键值；`+` 是空格。
         * 转义非法或出现 `;` 分隔符都算失败 —— Go 会返回 err，处理器据此 400。
         */
        private fun parseQuery(query: String): Map<String, List<String>> {
            val out = LinkedHashMap<String, MutableList<String>>()
            if (query.isEmpty()) return out
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val rawKey = if (eq < 0) pair else pair.substring(0, eq)
                val rawValue = if (eq < 0) "" else pair.substring(eq + 1)
                if (rawKey.contains(';') || rawValue.contains(';')) throw Invalid()
                val key = queryUnescape(rawKey) ?: throw Invalid()
                val value = queryUnescape(rawValue) ?: throw Invalid()
                out.getOrPut(key) { ArrayList() }.add(value)
            }
            return out
        }

    }
}

/**
 * `url.QueryUnescape`：`%xx` 按字节还原，`+` 变空格；`%` 后不足两位或非十六进制返回 null。
 *
 * Go 的 `url.ParseQuery` 遇到非法转义只丢弃该键值对（整体返回值带 err，但 `URL.Query()` 忽略它），
 * 所以这里给「宽容模式」留了出口；`Request.ParseForm` 则把 err 透出来让处理器 400。
 */
internal fun queryUnescape(s: String): String? {
    val out = ByteArrayOutputStream(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%') {
            if (i + 2 >= s.length) return null
            val hi = Character.digit(s[i + 1], 16)
            val lo = Character.digit(s[i + 2], 16)
            if (hi < 0 || lo < 0) return null
            out.write((hi shl 4) or lo)
            i += 3
            continue
        }
        if (c == '+') {
            out.write(' '.code)
        } else {
            // 非转义字符按 UTF-8 原样落字节：查询串里可以直接出现多字节字符
            val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes, 0, bytes.size)
        }
        i++
    }
    return String(out.toByteArray(), StandardCharsets.UTF_8)
}
