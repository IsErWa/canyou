package com.iserwa.canyou.net

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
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
}
