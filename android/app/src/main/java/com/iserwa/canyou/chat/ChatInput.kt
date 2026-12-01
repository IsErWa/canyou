package com.iserwa.canyou.chat

import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 客户端上行帧解码后的结构，字段与默认值照 `chat.chatInput` */
internal data class ChatInput(
    val type: String = "",
    val text: String = "",
    val name: String = "",
    val color: Int = 0,
    val limit: Int = 0,
    val requestId: String = "",
    val ids: List<Long> = emptyList(),
    val lastId: Long = 0,
)

/**
 * `json.Unmarshal(data, &chatInput)` 的最小复刻。
 *
 * 必须对齐的口径（对不上就会出现「PC 报错、安卓当合法」或反之）：
 * - 键名大小写不敏感（优先精确匹配），未知键跳过，重复键后者覆盖；
 * - 类型不符（字符串给数字、数字给字符串、数组里混入非整数）整体失败；
 * - `null` 表示「保持零值」，不算错；`ids: []` 是空列表；
 * - 整份输入必须恰好是一个 JSON 值（尾随垃圾内容非法），与 `json.Unmarshal` 一致；
 * - 数字必须是 JSON 整数形态，`1.0`、`1e3`、超出 int 范围都算错。
 *
 * 字符串转义、代理对合并与孤立代理转 U+FFFD 交给 [ChatJson]，与 Go 的 `encoding/json` 同源。
 */
internal object ChatInputParser {

    /** 上行帧是合法 UTF-8 文本且能解成对象时返回结构，否则返回 null（对应 `chat.go` 的 invalid） */
    fun parse(payload: ByteArray): ChatInput? {
        val text = decodeUtf8(payload) ?: return null
        return try {
            val reader = ChatJson(text)
            reader.skipSpace()
            reader.readValue(ChatInputReader()) as? ChatInput
        } catch (e: Exception) {
            null
        }
    }

    /** 严格 UTF-8；与 `utf8.Valid(data)` 同判据 */
    fun decodeUtf8(payload: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(payload))
            .toString()
    } catch (e: Exception) {
        null
    }
}

/**
 * 把 JSON 值读进 [ChatInput] 的累加器。
 *
 * 只关心 `chatInput` 里有的键；值类型不符直接抛异常，与 `json.Unmarshal` 的失败路径一致。
 */
internal class ChatInputReader {

    private val input = ChatInputBuilder()

    fun build(): ChatInput = input.build()

    fun field(name: String, value: ChatValue) {
        when (name.lowercase()) {
            "type" -> input.type = value.asString()
            "text" -> input.text = value.asString()
            "name" -> input.name = value.asString()
            "color" -> input.color = value.asInt()
            "limit" -> input.limit = value.asInt()
            "requestid" -> input.requestId = value.asString()
            "lastid" -> input.lastId = value.asLong()
            "ids" -> {
                val list = value.asArray()
                input.ids = list.map { it.asLong() }
            }
            // 未知键：与 json.Unmarshal 一样跳过
            else -> Unit
        }
    }
}

private class ChatInputBuilder {
    var type: String = ""
    var text: String = ""
    var name: String = ""
    var color: Int = 0
    var limit: Int = 0
    var requestId: String = ""
    var ids: List<Long> = emptyList()
    var lastId: Long = 0

    fun build(): ChatInput = ChatInput(type, text, name, color, limit, requestId, ids, lastId)
}

/** 一个已解析的 JSON 值；只有类型检查过关才能取值 */
internal sealed class ChatValue {
    class Str(val value: String) : ChatValue()
    class Num(val text: String, val integral: Boolean) : ChatValue()
    class Arr(val items: List<ChatValue>) : ChatValue()
    class Obj(val fields: List<Pair<String, ChatValue>>) : ChatValue()
    object Null : ChatValue()
    class Bool(val value: Boolean) : ChatValue()

    fun asString(): String = when (this) {
        is Str -> value
        Null -> ""
        else -> throw IllegalStateException("类型不符")
    }

    /** Go 解码进 `int` 的边界是平台宽度 64 位，但业务上仍按 int32 使用 */
    fun asInt(): Int {
        val value = asLong()
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) throw IllegalStateException("整数溢出")
        return value.toInt()
    }

    fun asLong(): Long = when (this) {
        is Num -> {
            if (!integral) throw IllegalStateException("不是整数")
            text.toLongOrNull() ?: throw IllegalStateException("整数溢出")
        }
        Null -> 0L
        else -> throw IllegalStateException("类型不符")
    }

    fun asArray(): List<ChatValue> = when (this) {
        is Arr -> items
        Null -> emptyList()
        else -> throw IllegalStateException("类型不符")
    }
}

/**
 * 极小的 JSON 读取器：只做「值 → [ChatValue]」与对象字段回调，够 `chatInput` 与探针用。
 * 解析完一个值后若还有非空白内容，按 `json.Unmarshal` 的「尾随垃圾」判错。
 */
internal class ChatJson(private val text: String) {

    private var at = 0

    fun skipSpace() {
        while (at < text.length && (text[at] == ' ' || text[at] == '\t' || text[at] == '\n' || text[at] == '\r')) at++
    }

    /**
     * 读一个值。传 [ChatInputReader] 时按对象字段分发（即解码进结构体），
     * 否则返回通用 [ChatValue]。读完后确认没有尾随内容。
     */
    fun readValue(reader: ChatInputReader? = null): Any? {
        skipSpace()
        val value = readAny(reader)
        skipSpace()
        if (at != text.length) throw IllegalStateException("尾随内容")
        return value
    }

    private fun readAny(reader: ChatInputReader?): Any? {
        skipSpace()
        if (at >= text.length) throw IllegalStateException("意外结束")
        return when (val c = text[at]) {
            '{' -> readObject(reader)
            '[' -> ChatValue.Arr(readArray())
            '"' -> ChatValue.Str(readString())
            't' -> {
                expect("true")
                ChatValue.Bool(true)
            }

            'f' -> {
                expect("false")
                ChatValue.Bool(false)
            }

            'n' -> {
                expect("null")
                ChatValue.Null
            }

            else -> {
                if (c == '-' || c in '0'..'9') readNumber() else throw IllegalStateException("非法字符")
            }
        }
    }

    private fun readObject(reader: ChatInputReader?): Any? {
        expect("{")
        val fields = ArrayList<Pair<String, ChatValue>>()
        skipSpace()
        if (peek() == '}') {
            at++
            return if (reader != null) reader.build() else ChatValue.Obj(fields)
        }
        while (true) {
            skipSpace()
            val key = readString()
            skipSpace()
            expect(":")
            skipSpace()
            if (reader != null) {
                // 结构体解码：每个键单独取值，类型不符直接失败
                reader.field(key, readAny(null) as ChatValue)
            } else {
                fields.add(key to (readAny(null) as ChatValue))
            }
            skipSpace()
            when (peek()) {
                ',' -> at++
                '}' -> {
                    at++
                    break
                }

                else -> throw IllegalStateException("对象未闭合")
            }
        }
        return if (reader != null) reader.build() else ChatValue.Obj(fields)
    }

    private fun readArray(): List<ChatValue> {
        expect("[")
        val items = ArrayList<ChatValue>()
        skipSpace()
        if (peek() == ']') {
            at++
            return items
        }
        while (true) {
            items.add(readAny(null) as ChatValue)
            skipSpace()
            when (peek()) {
                ',' -> at++
                ']' -> {
                    at++
                    break
                }

                else -> throw IllegalStateException("数组未闭合")
            }
        }
        return items
    }

    private fun readString(): String {
        expect("\"")
        val out = StringBuilder()
        while (at < text.length) {
            val c = text[at++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> {
                    if (at >= text.length) throw IllegalStateException("转义被截断")
                    when (val esc = text[at++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> out.appendCodePoint(readUnicodeEscape())
                        else -> throw IllegalStateException("非法转义 \\$esc")
                    }
                }

                c.code < 0x20 -> throw IllegalStateException("字符串里的裸控制字符")
                else -> out.append(c)
            }
        }
        throw IllegalStateException("字符串未闭合")
    }

    /** `\uXXXX`：成对代理合并、孤立代理转 U+FFFD（与 `encoding/json` 一致） */
    private fun readUnicodeEscape(): Int {
        val first = hex4()
        if (first in 0xD800..0xDBFF && at + 1 < text.length && text[at] == '\\' && text[at + 1] == 'u') {
            val mark = at
            at += 2
            val second = hex4()
            if (second in 0xDC00..0xDFFF) {
                return 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
            }
            at = mark
        }
        if (first in 0xD800..0xDFFF) return 0xFFFD
        return first
    }

    private fun hex4(): Int {
        if (at + 4 > text.length) throw IllegalStateException("\\u 被截断")
        var value = 0
        for (i in 0 until 4) {
            val digit = Character.digit(text[at++], 16)
            if (digit < 0) throw IllegalStateException("\\u 非十六进制")
            value = (value shl 4) or digit
        }
        return value
    }

    private fun readNumber(): ChatValue.Num {
        val start = at
        if (peek() == '-') at++
        if (at >= text.length || text[at] !in '0'..'9') throw IllegalStateException("非法数字")
        if (text[at] == '0') {
            at++
        } else {
            while (at < text.length && text[at] in '0'..'9') at++
        }
        var integral = true
        if (at < text.length && text[at] == '.') {
            integral = false
            at++
            if (at >= text.length || text[at] !in '0'..'9') throw IllegalStateException("非法小数")
            while (at < text.length && text[at] in '0'..'9') at++
        }
        if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
            integral = false
            at++
            if (at < text.length && (text[at] == '+' || text[at] == '-')) at++
            if (at >= text.length || text[at] !in '0'..'9') throw IllegalStateException("非法指数")
            while (at < text.length && text[at] in '0'..'9') at++
        }
        return ChatValue.Num(text.substring(start, at), integral)
    }

    private fun expect(literal: String) {
        if (!text.startsWith(literal, at)) throw IllegalStateException("期望 $literal")
        at += literal.length
    }

    private fun peek(): Char = if (at < text.length) text[at] else '\u0000'
}
