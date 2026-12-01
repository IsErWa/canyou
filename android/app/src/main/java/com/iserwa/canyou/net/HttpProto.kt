package com.iserwa.canyou.net

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * `net/http` 里那些「字节级细节」的复刻：日期格式与头名规范化。
 *
 * 对应 `tools/probe/java/HttpProto.java`，后者已由 A0-2 的报文比对固定下来。
 */
internal object HttpProto {

    /** Go 的 `http.TimeFormat`，恒为 GMT 偏移 */
    private const val TIME_FORMAT = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"

    private val HTTP_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern(TIME_FORMAT, Locale.US).withZone(ZoneOffset.UTC)

    fun httpDate(epochMillis: Long): String = HTTP_DATE.format(Instant.ofEpochMilli(epochMillis))

    /** Go 的 `http.ParseTime`：本项目只需要 `http.TimeFormat` 这一种 */
    fun parseHttpDate(value: String?): Long? {
        if (value.isNullOrEmpty()) return null
        return try {
            java.time.LocalDateTime.parse(value.trim(), HTTP_DATE).toEpochSecond(ZoneOffset.UTC) * 1000L
        } catch (e: java.time.format.DateTimeParseException) {
            null
        }
    }

    /** Go 的 `http.CanonicalHeaderKey`：首字母与 '-' 后大写，其余小写 */
    fun canonicalHeader(name: String): String {
        val sb = StringBuilder(name.length)
        var upper = true
        for (c in name) {
            var ch = c
            if (upper && ch in 'a'..'z') {
                ch = ch - 32
            } else if (!upper && ch in 'A'..'Z') {
                ch = ch + 32
            }
            upper = ch == '-'
            sb.append(ch)
        }
        return sb.toString()
    }

    // ---- MIME ----

    /**
     * `mime.TypeByExtension` 的本地子集。
     *
     * 取值以 A0-2 在 Windows 上实测 Go 的结果为准（`.css`/`.js`/`.svg` 在 PC 上是 `text/plain`，
     * 来自注册表而不是 Go 内置表），其余条目补自 Go 的 `builtinTypesLower`。
     * 两边必须一致，否则浏览器对预览的处置会不同。
     */
    fun typeByExtension(path: String): String {
        val dot = path.lastIndexOf('.')
        val slash = maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\'))
        if (dot < 0 || dot < slash) return ""
        return when (path.substring(dot).lowercase(Locale.ROOT)) {
            // A0-2 实测：Windows 上 Go 对这几个给出 text/plain
            ".txt", ".md", ".css", ".js", ".svg" -> "text/plain; charset=utf-8"
            ".html", ".htm" -> "text/html; charset=utf-8"
            ".json" -> "application/json"
            ".zip" -> "application/zip"
            ".pdf" -> "application/pdf"
            ".png" -> "image/png"
            ".jpg", ".jpeg" -> "image/jpeg"
            ".gif" -> "image/gif"
            ".webp" -> "image/webp"
            ".avif" -> "image/avif"
            ".wasm" -> "application/wasm"
            ".xml" -> "text/xml; charset=utf-8"
            ".mp4" -> "video/mp4"
            ".webm" -> "video/webm"
            ".mp3" -> "audio/mpeg"
            ".m4a" -> "audio/mp4"
            ".wav" -> "audio/wav"
            "" -> ""
            else -> ""
        }
    }

    /** `DetectContentType` 的尾部逻辑：签名表未命中时在 text/plain 与 octet-stream 间二选一 */
    fun detectContentType(head: ByteArray): String {
        val n = minOf(head.size, 512)
        if (startsWith(head, n, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))) {
            return "text/plain; charset=utf-8"
        }
        val ascii = { s: String -> s.toByteArray(StandardCharsets.US_ASCII) }
        if (startsWith(head, n, ascii("<?xm"))) return "text/xml; charset=utf-8"
        if (startsWith(head, n, ascii("<!DOC")) || startsWith(head, n, ascii("<HEAD")) ||
            startsWith(head, n, ascii("<BODY")) || startsWith(head, n, ascii("<html"))
        ) {
            return "text/html; charset=utf-8"
        }
        return if (isPrintable(head, n)) "text/plain; charset=utf-8" else "application/octet-stream"
    }

    /** 照搬 Go 的 isPrintable 判据 */
    private fun isPrintable(data: ByteArray, n: Int): Boolean {
        for (i in 0 until n) {
            val b = data[i].toInt() and 0xff
            if (b in 0x80 until 0xA0) return false
            if (b == 0x00 || b == 0x13) return false
            if (b <= 0x1F && b != 0x09 && b != 0x0A && b != 0x0D) return false
        }
        return true
    }

    private fun startsWith(data: ByteArray, n: Int, prefix: ByteArray): Boolean {
        if (n < prefix.size) return false
        for (i in prefix.indices) if (data[i] != prefix[i]) return false
        return true
    }

    // ---- Range（parseRange 的逐行移植） ----

    data class HttpRange(val start: Long, val length: Long) {
        fun contentRange(size: Long): String = "bytes $start-${start + length - 1}/$size"
    }

    /** [malformed] 对应 Go 的语法错误（忽略 Range 并回 416）；[noOverlap] 对应 errNoOverlap */
    class RangeResult(val ranges: List<HttpRange>, val malformed: Boolean, val noOverlap: Boolean)

    fun parseRange(spec: String?, size: Long): RangeResult {
        if (spec.isNullOrEmpty()) return RangeResult(emptyList(), false, false)
        if (!spec.startsWith("bytes=")) return RangeResult(emptyList(), true, false)
        val ranges = ArrayList<HttpRange>()
        var noOverlap = false
        for (raw in spec.substring("bytes=".length).split(",")) {
            val ra = raw.trim()
            if (ra.isEmpty()) continue
            val dash = ra.indexOf('-')
            if (dash < 0) return RangeResult(emptyList(), true, false)
            val start = ra.substring(0, dash).trim()
            val end = ra.substring(dash + 1).trim()
            val range: HttpRange
            if (start.isEmpty()) {
                if (end.isEmpty() || end[0] == '-') return RangeResult(emptyList(), true, false)
                val i = parseNonNegative(end) ?: return RangeResult(emptyList(), true, false)
                val len = minOf(i, size)
                range = HttpRange(size - len, size - (size - len))
            } else {
                val i = parseNonNegative(start) ?: return RangeResult(emptyList(), true, false)
                if (i >= size) {
                    noOverlap = true
                    continue
                }
                if (end.isEmpty()) {
                    range = HttpRange(i, size - i)
                } else {
                    val j = parseNonNegative(end) ?: return RangeResult(emptyList(), true, false)
                    if (i > j) return RangeResult(emptyList(), true, false)
                    val last = minOf(j, size - 1)
                    range = HttpRange(i, last - i + 1)
                }
            }
            ranges.add(range)
        }
        if (noOverlap && ranges.isEmpty()) return RangeResult(emptyList(), false, true)
        return RangeResult(ranges, false, false)
    }

    /** Go 用 `strconv.ParseInt` 且拒负；带 '+' 号可接受，溢出即非法 */
    private fun parseNonNegative(s: String): Long? {
        if (s.isEmpty()) return null
        var i = 0
        if (s[0] == '+' || s[0] == '-') {
            if (s[0] == '-') return null
            i = 1
        }
        if (i >= s.length) return null
        var v = 0L
        while (i < s.length) {
            val c = s[i]
            if (c < '0' || c > '9') return null
            v = v * 10 + (c - '0')
            if (v > Long.MAX_VALUE / 2) return null // 溢出视为非法，与 Go 的 ErrRange 效果一致
            i++
        }
        return v
    }

    fun sumRangesSize(ranges: List<HttpRange>): Long = ranges.sumOf { it.length }

    // ---- 前置条件（checkPreconditions 的移植） ----

    const val COND_NONE = 0
    const val COND_TRUE = 1
    const val COND_FALSE = 2

    /** Go 的 scanETag：允许 W/ 前缀，必须成对引号 */
    fun scanETag(value: String): String {
        val s = value.trim()
        var start = 0
        if (s.startsWith("W/")) start = 2
        if (s.length - start < 2 || s[start] != '"') return ""
        var i = start + 1
        while (i < s.length) {
            val c = s[i].code
            if (c == 0x21 || (c in 0x23..0x7E) || c >= 0x80) {
                i++
                continue
            }
            if (c == '"'.code) return s.substring(0, i + 1)
            return ""
        }
        return ""
    }

    /** 无 If-Match 即 condNone；有头但响应没 ETag 时永不匹配 → condFalse（FileServer 从不发 ETag） */
    fun checkIfMatch(value: String?, responseEtag: String?): Int {
        val raw = value ?: return COND_NONE
        if (raw.isEmpty()) return COND_NONE
        var buf = raw
        while (true) {
            buf = buf.trim()
            if (buf.isEmpty()) break
            if (buf[0] == ',') {
                buf = buf.substring(1)
                continue
            }
            if (buf[0] == '*') return COND_TRUE
            val etag = scanETag(buf)
            if (etag.isEmpty()) break
            if (etagStrongMatch(etag, responseEtag)) return COND_TRUE
            buf = buf.substring(etag.length)
        }
        return COND_FALSE
    }

    fun checkIfUnmodifiedSince(value: String?, modtimeMillis: Long): Int {
        if (value.isNullOrEmpty() || modtimeMillis == 0L) return COND_NONE
        val t = parseHttpDate(value) ?: return COND_NONE
        return if (modtimeMillis / 1000L <= t / 1000L) COND_TRUE else COND_FALSE
    }

    /** 强比较：完全相等，响应无 ETag 时永不成立 */
    fun etagStrongMatch(a: String, b: String?): Boolean = !b.isNullOrEmpty() && a == b

    /** 弱比较：忽略 W/ 前缀，响应无 ETag 时永不成立 */
    fun etagWeakMatch(a: String, b: String?): Boolean =
        !b.isNullOrEmpty() && stripWeak(a) == stripWeak(b)

    fun checkIfNoneMatch(value: String?, responseEtag: String?): Int {
        val raw = value ?: return COND_NONE
        if (raw.isEmpty()) return COND_NONE
        var buf = raw
        while (true) {
            buf = buf.trim()
            if (buf.isEmpty()) break
            if (buf[0] == ',') {
                buf = buf.substring(1)
                continue
            }
            if (buf[0] == '*') return COND_FALSE
            val etag = scanETag(buf)
            if (etag.isEmpty()) break
            if (etagWeakMatch(etag, responseEtag)) return COND_FALSE
            buf = buf.substring(etag.length)
        }
        return COND_TRUE
    }

    private fun stripWeak(etag: String): String = if (etag.startsWith("W/")) etag.substring(2) else etag

    fun checkIfModifiedSince(value: String?, modtimeMillis: Long): Int {
        if (value.isNullOrEmpty() || modtimeMillis == 0L) return COND_NONE
        val t = parseHttpDate(value) ?: return COND_NONE
        // Last-Modified 只有秒精度，比较前同样截断
        return if (modtimeMillis / 1000L <= t / 1000L) COND_FALSE else COND_TRUE
    }

    /** If-Range：先看 ETag 强比较（无 ETag 即不匹配），否则按秒比较修改时间 */
    fun checkIfRange(value: String?, responseEtag: String?, modtimeMillis: Long): Int {
        if (value.isNullOrEmpty()) return COND_NONE
        val etag = scanETag(value)
        if (etag.isNotEmpty()) return if (etagStrongMatch(etag, responseEtag)) COND_TRUE else COND_FALSE
        if (modtimeMillis == 0L) return COND_FALSE
        val t = parseHttpDate(value) ?: return COND_FALSE
        return if (t / 1000L == modtimeMillis / 1000L) COND_TRUE else COND_FALSE
    }
}
