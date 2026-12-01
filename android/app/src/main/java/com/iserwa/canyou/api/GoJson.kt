package com.iserwa.canyou.api

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Go `encoding/json` 的最小复刻：只负责写，不解析。
 *
 * 为什么要自己写而不用现成库：`json.Marshal` 的字符串转义不是「随便怎么转都行」——
 * Go 默认开启 HTML 转义，`<` `>` `&` 会变成 `\u003c` `\u003e` `\u0026`，
 * U+2028/U+2029 也会被转义；字段顺序则是结构体声明顺序。
 * A4-2 的双端 diff 是逐字节比对的，任何一条对不上都会直接报差异。
 *
 * 数字只支持整数（本项目没有浮点字段），布尔与 null 直出。
 */
class GoJsonWriter {

    private val out = ByteArrayOutputStream(256)

    /** 每层容器是否已经写过元素，用于决定要不要补逗号 */
    private val hasItems = ArrayList<Boolean>()

    /** 刚写完一个 key，下一个值不能再补逗号 */
    private var afterName = false

    fun beginObject() = open('{')

    fun endObject() = close('}')

    fun beginArray() = open('[')

    fun endArray() = close(']')

    /** 对象里的键；调用后必须紧跟一个值 */
    fun name(name: String) {
        separator()
        writeEscaped(name)
        raw(':')
        afterName = true
    }

    fun value(text: String) {
        separator()
        writeEscaped(text)
    }

    fun value(flag: Boolean) {
        separator()
        raw(if (flag) "true" else "false")
    }

    fun value(number: Long) {
        separator()
        raw(number.toString())
    }

    /** Go 里 nil 切片/指针字段的形态；注意 `items` 字段没有 omitempty，错误响应就是 `null` */
    fun nullValue() {
        separator()
        raw("null")
    }

    /** 以换行收尾，对应 `json.NewEncoder(...).Encode` 末尾补的那一个 `\n` */
    fun finish(): ByteArray {
        out.write('\n'.code)
        return out.toByteArray()
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun open(c: Char) {
        separator()
        raw(c)
        hasItems.add(false)
    }

    private fun close(c: Char) {
        hasItems.removeAt(hasItems.size - 1)
        raw(c)
    }

    private fun separator() {
        if (afterName) {
            afterName = false
            return
        }
        if (hasItems.isEmpty()) return
        val last = hasItems.size - 1
        if (hasItems[last]) raw(',') else hasItems[last] = true
    }

    private fun raw(c: Char) {
        out.write(c.code)
    }

    private fun raw(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.write(bytes, 0, bytes.size)
    }

    /** 逐条照抄 `encoding/json` 的 `encodeState.string`（escapeHTML = true） */
    private fun writeEscaped(text: String) {
        raw('"')
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> raw("\\\"")
                c == '\\' -> raw("\\\\")
                c == '\n' -> raw("\\n")
                c == '\r' -> raw("\\r")
                c == '\t' -> raw("\\t")
                c.code < 0x20 -> raw(String.format("\\u%04x", c.code))
                c == '<' -> raw("\\u003c")
                c == '>' -> raw("\\u003e")
                c == '&' -> raw("\\u0026")
                c == '\u2028' -> raw("\\u2028")
                c == '\u2029' -> raw("\\u2029")
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                        raw(text.substring(i, i + 2))
                        i++
                    } else {
                        raw("\\ufffd") // 孤立代理：Go 遇到非法 UTF-8 也是写 U+FFFD
                    }
                }
                Character.isLowSurrogate(c) -> raw("\\ufffd")
                // 必须按 String 写：raw(Char) 是写单个字节，CJK 会被截成低 8 位
                else -> raw(c.toString())
            }
            i++
        }
        raw('"')
    }
}
