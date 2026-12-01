package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.share.PathUtil
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * `POST /api/list`：目录列表接口，照 `internal/share/listing.go` 逐条对齐。
 *
 * 契约里容易踩的点：
 * - 请求体只认 `{"path": "..."}`，最多读 64 KiB；`path` 缺省或为 `null` 时按根目录处理；
 * - 路径一律 `path.Clean("/" + path)`，穿越只能收敛到根内；
 * - 排序是「目录优先 → 修改时间从新到旧 → 名称升序」，时间只到秒或毫秒的差异会让顺序抖动；
 * - JSON 必须逐字节对齐 Go：字段顺序、`items` 无元素时是 `[]` 而错误时是 `null`、
 *   文件名里的 `&`/`<`/`>` 要转成 `\u0026` 之类（见 [GoJsonWriter]）。
 */
class ListApi(private val root: File) {

    /** 状态码 + 实体；给对拍脚本用，实际响应还要补头部 */
    class Reply(val status: Int, val body: ByteArray)

    fun serve(request: HttpRequest, response: HttpResponse) {
        val reply = respond(request.method, readBody(request.body))
        response.header("Content-Type", "application/json; charset=utf-8")
        response.header("Cache-Control", "no-store")
        response.status = reply.status
        response.write(reply.body)
    }

    /**
     * 不依赖 socket 的响应计算：`method` 与原始请求体进去，状态码与实体出来。
     * 真实 HTTP 路径与对拍脚本走同一份逻辑，避免「测试过了线上不过」。
     */
    fun respond(method: String, body: ByteArray): Reply {
        if (method != "POST") return failure(405, "目录列表仅支持 POST")
        val rawPath = try {
            BodyPath.extract(body)
        } catch (e: BodyPath.Invalid) {
            return failure(400, "请求体格式错误")
        }
        val reqPath = PathUtil.clean("/" + rawPath)
        val dir = File(root, reqPath)
        // 非法路径（NUL、盘符冒号等）在 Windows 上可能直接抛运行时异常；Go 的 Stat 只会报错
        val usable = try {
            dir.exists() && dir.isDirectory
        } catch (e: RuntimeException) {
            false
        }
        if (!usable) return failure(404, "目录不存在")
        val items = buildListing(dir) ?: return failure(500, "读取目录失败")

        val json = GoJsonWriter()
        json.beginObject()
        json.name("ok")
        json.value(true)
        json.name("path")
        json.value(reqPath)
        if (reqPath != "/") {
            json.name("parent")
            json.value(PathUtil.dir(reqPath))
        }
        json.name("items")
        json.beginArray()
        for (item in items) {
            writeItem(json, item, reqPath)
        }
        json.endArray()
        json.endObject()
        return Reply(200, json.finish())
    }

    private fun readBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream(256)
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (total < BODY_LIMIT) {
            val want = minOf(BUF_SIZE, BODY_LIMIT - total)
            val n = input.read(buf, 0, want)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun failure(status: Int, message: String): Reply {
        val json = GoJsonWriter()
        json.beginObject()
        json.name("ok")
        json.value(false)
        json.name("items")
        json.nullValue() // 错误分支的 items 是 nil 切片，Go 会写成 null 而不是 []
        json.name("message")
        json.value(message)
        json.endObject()
        return Reply(status, json.finish())
    }

    private fun writeItem(json: GoJsonWriter, item: Item, reqPath: String) {
        json.beginObject()
        json.name("name")
        json.value(item.name)
        json.name("link")
        json.value(PathUtil.join(reqPath, item.name) + if (item.isDirectory) "/" else "")
        json.name("path")
        json.value(PathUtil.join(reqPath, item.name))
        json.name("icon")
        json.value(if (item.isDirectory) ICON_DIR else ICON_FILE)
        json.name("size")
        json.value(if (item.isDirectory) "" else humanSize(item.size))
        json.name("modTime")
        json.value(modTimeFormat.format(Instant.ofEpochMilli(item.modified).atZone(ZoneId.systemDefault())))
        json.name("isDir")
        json.value(item.isDirectory)
        json.endObject()
    }

    /** 读取目录并按 Go 的 comparator 排序；返回 null 表示读目录失败（对应 500） */
    private fun buildListing(dir: File): List<Item>? {
        val files = try {
            dir.listFiles()
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val items = ArrayList<Item>(files.size)
        for (file in files) {
            // Go 侧 entry.Info() 失败会跳过该条目；Java 没有单独的 stat，读不到的属性按 0 处理
            items.add(Item(file.name, file.isDirectory, file.length(), file.lastModified()))
        }
        items.sortWith(
            compareByDescending<Item> { it.isDirectory }
                .thenByDescending { it.modified }
                .thenBy { it.name }
        )
        return items
    }

    /** 字节数的人类可读形式，与 Go 的 `humanSize` 同算法（含 `%.1f` 的银行家舍入） */
    private fun humanSize(size: Long): String {
        if (size < UNIT) return "$size B"
        var div = UNIT
        var exp = 0
        var n = size / UNIT
        while (n >= UNIT) {
            div *= UNIT
            n /= UNIT
            exp++
        }
        val scaled = BigDecimal.valueOf(size.toDouble() / div.toDouble()).setScale(1, RoundingMode.HALF_EVEN)
        return scaled.toPlainString() + " " + "KMGTPE"[exp] + "B"
    }

    private class Item(val name: String, val isDirectory: Boolean, val size: Long, val modified: Long)

    private companion object {
        const val BODY_LIMIT = 64 * 1024
        const val BUF_SIZE = 8 * 1024
        const val UNIT = 1024L
        const val ICON_FILE = "📄"
        const val ICON_DIR = "📁"
        // DateTimeFormatter 线程安全；SimpleDateFormat 不是，多连接并发会串格式
        val modTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
    }
}

/**
 * 只解析出 `path` 字段的极简 JSON 读取器，行为按 Go `json.Decoder` 的实际表现：
 * 顶层必须是对象或 `null`（数组/字符串/数字一律 400）、`path` 必须是字符串或 `null`、
 * 其余字段与尾随内容都跳过；JSON 语法错误同样 400。
 */
internal class BodyPath private constructor(private val text: String) {

    class Invalid : Exception()

    private var i = 0

    private fun skipSpace() {
        while (i < text.length) {
            val c = text[i]
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') return
            i++
        }
    }

    private fun peek(): Char {
        if (i >= text.length) throw Invalid()
        return text[i]
    }

    private fun expect(c: Char) {
        if (peek() != c) throw Invalid()
        i++
    }

    private fun readTop(): String {
        skipSpace()
        when (peek()) {
            'n' -> {
                readLiteral("null")
                return ""
            }
            '{' -> return readObject()
            else -> throw Invalid() // 顶层必须是对象或 null
        }
    }

    private fun readObject(): String {
        expect('{')
        var path = ""
        skipSpace()
        if (peek() == '}') {
            i++
            return path
        }
        while (true) {
            skipSpace()
            val key = readString()
            skipSpace()
            expect(':')
            skipSpace()
            if (key == "path") {
                path = readPathValue()
            } else {
                skipValue()
            }
            skipSpace()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    return path
                }
                else -> throw Invalid()
            }
        }
    }

    /** `path` 只接受字符串或 null；给数字/布尔/对象都会让 Go 的解码直接失败 */
    private fun readPathValue(): String {
        if (peek() == 'n') {
            readLiteral("null")
            return ""
        }
        if (peek() != '"') throw Invalid()
        return readString()
    }

    private fun readString(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            if (i >= text.length) throw Invalid()
            val c = text[i++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> sb.append(readEscape())
                c.code < 0x20 -> throw Invalid() // 裸控制字符在 JSON 里非法
                else -> sb.append(c)
            }
        }
    }

    private fun readEscape(): Char {
        if (i >= text.length) throw Invalid()
        val c = text[i++]
        return when (c) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (i + 4 > text.length) throw Invalid()
                val code = text.substring(i, i + 4).toIntOrNull(16) ?: throw Invalid()
                i += 4
                code.toChar()
            }
            else -> throw Invalid()
        }
    }

    private fun skipValue() {
        when (peek()) {
            '{' -> skipObject()
            '[' -> skipArray()
            '"' -> readString()
            't' -> readLiteral("true")
            'f' -> readLiteral("false")
            'n' -> readLiteral("null")
            else -> readNumber()
        }
    }

    private fun skipObject() {
        expect('{')
        skipSpace()
        if (peek() == '}') {
            i++
            return
        }
        while (true) {
            skipSpace()
            readString()
            skipSpace()
            expect(':')
            skipSpace()
            skipValue()
            skipSpace()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    return
                }
                else -> throw Invalid()
            }
        }
    }

    private fun skipArray() {
        expect('[')
        skipSpace()
        if (peek() == ']') {
            i++
            return
        }
        while (true) {
            skipSpace()
            skipValue()
            skipSpace()
            when (peek()) {
                ',' -> i++
                ']' -> {
                    i++
                    return
                }
                else -> throw Invalid()
            }
        }
    }

    private fun readLiteral(word: String) {
        if (i + word.length > text.length || text.substring(i, i + word.length) != word) throw Invalid()
        i += word.length
    }

    /** JSON 数字：`-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?`，其余一律 400 */
    private fun readNumber() {
        val start = i
        if (i < text.length && text[i] == '-') i++
        if (i >= text.length) throw Invalid()
        if (text[i] == '0') {
            i++
        } else {
            if (text[i] !in '1'..'9') throw Invalid()
            while (i < text.length && text[i] in '0'..'9') i++
        }
        if (i < text.length && text[i] == '.') {
            i++
            if (i >= text.length || text[i] !in '0'..'9') throw Invalid()
            while (i < text.length && text[i] in '0'..'9') i++
        }
        if (i < text.length && (text[i] == 'e' || text[i] == 'E')) {
            i++
            if (i < text.length && (text[i] == '+' || text[i] == '-')) i++
            if (i >= text.length || text[i] !in '0'..'9') throw Invalid()
            while (i < text.length && text[i] in '0'..'9') i++
        }
        if (i == start) throw Invalid()
    }

    companion object {
        /** 解析失败抛 [Invalid]；空请求体与半个对象都算失败（Go 的 Decode 返回 io.EOF / unexpected EOF） */
        fun extract(body: ByteArray): String = BodyPath(String(body, StandardCharsets.UTF_8)).readTop()
    }
}
