package com.iserwa.canyou.api

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Go `time.Time` 在本项目里出现的两种文本形态，逐字节对齐。
 *
 * 记录与条目明细都用 RFC3339Nano：本地时区、小数秒去掉末尾 0、整秒时不带小数点、
 * 零偏移写成 `Z`。Android 侧没有 `time` 包，这里按 Go 的 `layoutRFC3339Nano`
 * = `2006-01-02T15:04:05.999999999Z07:00` 手工拼装。
 */
object GoTime {

    private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    /** `t.Format(time.RFC3339Nano)`，[unixMillis] 为毫秒时间戳 */
    fun rfc3339Nano(unixMillis: Long): String {
        val zoned = Instant.ofEpochMilli(unixMillis).atZone(ZoneId.systemDefault())
        val text = StringBuilder(35)
        text.append(DATE_TIME.format(zoned))
        val nanos = zoned.nano
        if (nanos != 0) {
            text.append('.')
            val digits = StringBuilder(9)
            var value = nanos
            for (i in 0 until 9) {
                digits.append((value % 10).toString())
                value /= 10
            }
            digits.reverse()
            while (digits.isNotEmpty() && digits[digits.length - 1] == '0') {
                digits.deleteCharAt(digits.length - 1)
            }
            text.append(digits)
        }
        val offset = zoned.offset.totalSeconds
        appendOffset(text, offset)
        return text.toString()
    }

    /**
     * `time.Now().Format(time.RFC3339)`：整秒、无小数、零偏移写 `Z`，其余写 `±HH:MM`。
     * `allowed_devices.authorized_at` 用的就是这个形态。
     */
    fun nowRfc3339(): String = rfc3339(System.currentTimeMillis())

    /** 同 [nowRfc3339]，参数为毫秒时间戳 */
    fun rfc3339(unixMillis: Long): String {
        val zoned = Instant.ofEpochMilli(unixMillis).atZone(ZoneId.systemDefault())
        val text = StringBuilder(25)
        text.append(DATE_TIME.format(zoned))
        appendOffset(text, zoned.offset.totalSeconds)
        return text.toString()
    }

    /**
     * `time.Now().UTC().Format(time.RFC3339Nano)`：聊天消息与 presence 事件用的就是它。
     * 与 [rfc3339Nano] 的唯一区别是时区固定为 UTC（偏移量写 `Z`）。
     */
    fun nowUtcRfc3339Nano(): String = utcRfc3339Nano(System.currentTimeMillis())

    /** 同 [nowUtcRfc3339Nano]，参数为毫秒时间戳 */
    fun utcRfc3339Nano(unixMillis: Long): String {
        val zoned = Instant.ofEpochMilli(unixMillis).atZone(ZoneOffset.UTC)
        val text = StringBuilder(35)
        text.append(DATE_TIME.format(zoned))
        val nanos = zoned.nano
        if (nanos != 0) {
            text.append('.')
            val digits = StringBuilder(9)
            var value = nanos
            for (i in 0 until 9) {
                digits.append((value % 10).toString())
                value /= 10
            }
            digits.reverse()
            while (digits.isNotEmpty() && digits[digits.length - 1] == '0') {
                digits.deleteCharAt(digits.length - 1)
            }
            text.append(digits)
        }
        text.append('Z')
        return text.toString()
    }

    private fun appendOffset(text: StringBuilder, offset: Int) {
        if (offset == 0) {
            text.append('Z')
            return
        }
        val abs = if (offset < 0) -offset else offset
        text.append(if (offset < 0) '-' else '+')
        text.append(pad2(abs / 3600)).append(':').append(pad2(abs % 3600 / 60))
    }

    private fun pad2(value: Int): String = if (value < 10) "0$value" else value.toString()
}
