package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.store.DownloadRecord
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * `share/download.go` 的 `ServeAPI`：POST `/api/downloads`。
 *
 * 默认返回当前设备的记录列表、在途数量与保留条数；`action=clear` 清空本设备记录、
 * `action=delete` 按 ids 选择性删除（跳过进行中记录）、`action=retention` 设置保留条数
 * （0 为不自动删除），随后一律回灌最新状态。
 *
 * 注意响应体是 `map[string]any` 经 `encoding/json` 序列化的结果：**键按字典序**输出
 * （`active` < `ok` < `records` < `retention`），记录本身仍按结构体字段顺序。逐字节
 * 对拍靠的就是这一条，不能按结构体顺序写。
 */
class DownloadsApi(private val recorder: DownloadRecorder) {

    private val store = recorder.store

    fun serve(request: HttpRequest, response: HttpResponse) {
        if (request.method != "POST") {
            httpError(response, 405, "方法不允许")
            return
        }
        response.header("Content-Type", "application/json; charset=utf-8")
        response.header("Cache-Control", "no-store")
        val did = deviceIdOf(request)
        if (did.isEmpty()) {
            reply(response, 400, failure("缺少有效的设备标识，无法查看下载记录"))
            return
        }
        val body = readBody(request.body)
        when (body.action) {
            "clear" -> try {
                store.clear(did)
            } catch (e: Exception) {
                reply(response, 500, failure("清空下载记录失败，请重试"))
                return
            }

            "delete" -> try {
                store.delete(did, body.ids)
            } catch (e: Exception) {
                reply(response, 500, failure("删除下载记录失败，请重试"))
                return
            }

            "retention" -> try {
                store.setRetention(did, body.limit)
            } catch (e: Exception) {
                // Go 这里对任何错误都回 400 + err.Error()，包括越界与落库失败
                reply(response, 400, failure(e.message ?: ""))
                return
            }
        }
        val records = try {
            store.load(did, 0)
        } catch (e: Exception) {
            reply(response, 500, failure("读取下载记录失败，请重试"))
            return
        }
        val retention = try {
            store.retention(did)
        } catch (e: Exception) {
            0
        }
        reply(response, 200, success(records, recorder.activeCount(did), retention))
    }

    // ---- 请求体 ----

    /** 与 Go 解码目标同形的请求体；解析失败时保留已解出的字段（`json.Decoder` 的行为） */
    private class Body(var action: String = "", var limit: Int = 0, var ids: List<Long> = emptyList())

    private fun readBody(input: InputStream): Body {
        val out = ByteArrayOutputStream(64)
        val buffer = ByteArray(4096)
        var remaining = MAX_BODY_BYTES
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (n <= 0) break
            out.write(buffer, 0, n)
            remaining -= n
        }
        val body = Body()
        try {
            BodyScan(String(out.toByteArray(), StandardCharsets.UTF_8)).fill(body)
        } catch (e: Exception) {
            // 截断、类型不符都只影响后面的字段，已解出的值照 Go 的行为保留
        }
        return body
    }

    /**
     * 极小的 JSON 解码器：只认 `{"action":string,"limit":int,"ids":[int]}` 这一层。
     * 重复键后值覆盖前值（`encoding/json` 同）；未知键整体跳过；数字必须是整数
     * （`1.0` / `1e3` 在 Go 里解码进 int 会失败，这里同样让调用方走兜底值）。
     */
    private class BodyScan(private val text: String) {

        private var i = 0

        fun fill(body: Body) {
            skipSpace()
            expect('{')
            while (true) {
                skipSpace()
                if (peek() == '}') {
                    i++
                    return
                }
                val key = readString()
                skipSpace()
                expect(':')
                skipSpace()
                when (key) {
                    "action" -> body.action = readNullable { readString() } ?: ""
                    "limit" -> body.limit = (readNullable { readInteger() } ?: 0L).let {
                        // Go 把 JSON 数字解进 int：越界即解码失败，字段保持原值
                        if (it < Int.MIN_VALUE || it > Int.MAX_VALUE) throw IllegalStateException("整数越界")
                        it.toInt()
                    }

                    // 先挂上空列表再填：解析中途失败时已解出的前缀要留下（json.Decoder 同样写回部分切片）
                    "ids" -> {
                        val ids = ArrayList<Long>()
                        body.ids = ids
                        readIdsInto(ids)
                    }

                    else -> skipValue()
                }
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        private fun readIdsInto(ids: MutableList<Long>) {
            if (peek() == 'n') {
                readLiteral("null")
                return
            }
            expect('[')
            skipSpace()
            if (peek() == ']') {
                i++
                return
            }
            while (true) {
                ids.add(readNullable { readInteger() } ?: 0L)
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
                skipSpace()
            }
        }

        private fun <T> readNullable(read: () -> T): T? {
            skipSpace()
            if (peek() == 'n') {
                readLiteral("null") // JSON null 不算错误，字段保持零值
                return null
            }
            return read()
        }

        private fun readInteger(): Long {
            val start = i
            if (peek() == '-') i++
            while (i < text.length && text[i] in '0'..'9') i++
            if (i == start || (i == start + 1 && text[start] == '-')) throw IllegalStateException("非法数字")
            // 小数与指数在 Go 里解码进 int 会失败，这里也拒绝，交给调用方走零值
            if (i < text.length && (text[i] == '.' || text[i] == 'e' || text[i] == 'E')) {
                throw IllegalStateException("非法整数")
            }
            return text.substring(start, i).toLong()
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = peek()
                i++
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> sb.append(readEscape())
                    else -> sb.append(c)
                }
            }
        }

        private fun readEscape(): Char {
            val c = peek()
            i++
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
                    if (i + 4 > text.length) throw IllegalStateException("非法转义")
                    val code = text.substring(i, i + 4).toInt(16)
                    i += 4
                    code.toChar()
                }

                else -> throw IllegalStateException("非法转义")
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
                else -> readInteger()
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

                    else -> throw IllegalStateException("非法 JSON")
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

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        private fun readLiteral(word: String) {
            if (i + word.length > text.length || text.substring(i, i + word.length) != word) {
                throw IllegalStateException("非法字面量")
            }
            i += word.length
        }

        private fun skipSpace() {
            while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\r' || text[i] == '\n')) i++
        }

        private fun peek(): Char {
            if (i >= text.length) throw IllegalStateException("JSON 截断")
            return text[i]
        }

        /** 断言并**消费**当前字符（调用方都期望指针落在这个字符之后） */
        private fun expect(c: Char) {
            if (peek() != c) throw IllegalStateException("期望 $c")
            i++
        }
    }

    // ---- 响应体 ----

    private fun reply(response: HttpResponse, status: Int, body: ByteArray) {
        response.status = status
        response.write(body)
    }

    private fun failure(message: String): ByteArray {
        val json = GoJsonWriter()
        json.beginObject()
        json.name("message")
        json.value(message)
        json.name("ok")
        json.value(false)
        json.endObject()
        return json.finish()
    }

    private fun success(records: List<DownloadRecord>, active: Int, retention: Int): ByteArray {
        val json = GoJsonWriter()
        json.beginObject()
        json.name("active")
        json.value(active.toLong())
        json.name("ok")
        json.value(true)
        json.name("records")
        json.beginArray()
        for (record in records) writeRecord(json, record)
        json.endArray()
        json.name("retention")
        json.value(retention.toLong())
        json.endObject()
        return json.finish()
    }

    private fun writeRecord(json: GoJsonWriter, record: DownloadRecord) {
        json.beginObject()
        json.name("id")
        json.value(record.id)
        json.name("kind")
        json.value(record.kind)
        json.name("name")
        json.value(record.name)
        if (record.files.isNotEmpty()) {
            // Go 的 `omitempty`：空切片整个字段不出现
            json.name("files")
            json.beginArray()
            for (file in record.files) {
                json.beginObject()
                json.name("name")
                json.value(file.name)
                json.name("size")
                json.value(file.size)
                if (file.modified.isNotEmpty()) {
                    json.name("modified")
                    json.value(file.modified)
                }
                json.endObject()
            }
            json.endArray()
        }
        json.name("count")
        json.value(record.count.toLong())
        json.name("total")
        json.value(record.total)
        json.name("bytes")
        json.value(record.bytes)
        json.name("started")
        json.value(record.started)
        json.name("ended")
        json.value(record.ended)
        json.name("status")
        json.value(record.status)
        json.endObject()
    }

    companion object {

        /** Go 的 `io.LimitReader(request.Body, 1<<16)`：只解前 64 KiB */
        const val MAX_BODY_BYTES = 1 shl 16
    }
}
