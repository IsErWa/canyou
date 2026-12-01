// 下载记账的对拍探针：读 godownloads 生成的步骤清单，把同一串步骤交给 Kotlin 实现
// （DownloadStore + DownloadRecorder + DownloadsApi），打印与 Go oracle 完全相同的文本，
// 由 scripts/check-downloads.ps1 逐行比对。
//
// 步骤清单由 Go 侧先执行再写盘，两边跑的是同一份用例，不存在「各写一套」的分叉风险。
// 时间戳统一在打印时归一化成 TS（两边时钟不同），其余字段逐字比对。
package probe

import com.iserwa.canyou.api.DownloadRecorder
import com.iserwa.canyou.api.DownloadsApi
import com.iserwa.canyou.api.Transfer
import com.iserwa.canyou.api.TransferFile
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.store.DownloadFileEntry
import com.iserwa.canyou.store.DownloadRecord
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.MemoryDownloadDb
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.system.exitProcess

/** 记账时钟固定成整秒：启动时间不影响结果，打印前还会归一化成 TS */
private const val FIXED_TIME = "2023-11-14T22:13:21Z"

fun main(args: Array<String>) {
    val cases = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/downloadcases.txt")
    if (!cases.isFile) {
        System.err.println("找不到用例清单: $cases")
        exitProcess(2)
    }
    // 直接写 UTF-8 文件：CJK 名称若经控制台编码往返（尤其 PS 5.1 的 GBK）会与 Go 侧对不上
    val sink = if (args.size > 1) PrintStream(File(args[1]), "UTF-8") else System.out

    val store = DownloadStore(MemoryDownloadDb())
    val recorder = DownloadRecorder(store, now = { FIXED_TIME })
    val api = DownloadsApi(recorder)
    val handles = ArrayList<Transfer>()
    val declared = ArrayList<Long>()

    var failures = 0
    val lines = cases.readLines(StandardCharsets.UTF_8)
    for ((index, line) in lines.withIndex()) {
        if (line.isEmpty()) continue
        val fields = line.split("\t")
        val op = fields[0]
        sink.println("=== %02d %s".format(index, op))
        try {
            when (op) {
                "reset" -> sink.println("ok")
                "dump" -> dump(sink, store, recorder, field(fields, 1))
                "begin" -> {
                    val request = didRequest(field(fields, 6), field(fields, 7))
                    val transfer = recorder.begin(
                        request,
                        field(fields, 1),
                        unb64(field(fields, 2)),
                        parseTransferFiles(unb64(field(fields, 3))),
                        field(fields, 4).ifEmpty { "0" }.toInt(),
                        field(fields, 5).ifEmpty { "0" }.toLong(),
                    )
                    if (transfer == null) {
                        sink.println("handle: none")
                    } else {
                        handles.add(transfer)
                        declared.add(-1L)
                        sink.println("handle: ${handles.size - 1}")
                    }
                }

                "start" -> report(sink) {
                    val record = store.start(
                        field(fields, 1),
                        DownloadRecord(
                            kind = field(fields, 2),
                            name = unb64(field(fields, 3)),
                            files = parseFiles(unb64(field(fields, 4))),
                            count = field(fields, 5).ifEmpty { "0" }.toInt(),
                            total = field(fields, 6).ifEmpty { "0" }.toLong(),
                            started = field(fields, 7),
                        ),
                    )
                    sink.println("id: ${record.id}")
                }

                "append" -> report(sink) {
                    val record = store.append(
                        field(fields, 1),
                        DownloadRecord(
                            kind = field(fields, 2),
                            name = unb64(field(fields, 3)),
                            files = parseFiles(unb64(field(fields, 4))),
                            count = field(fields, 5).ifEmpty { "0" }.toInt(),
                            total = field(fields, 6).ifEmpty { "0" }.toLong(),
                            bytes = field(fields, 7).ifEmpty { "0" }.toLong(),
                            started = field(fields, 8),
                            ended = field(fields, 9),
                            status = field(fields, 10),
                        ),
                    )
                    sink.println("id: ${record.id}")
                }

                "finish" -> report(sink) {
                    store.finish(
                        field(fields, 1),
                        field(fields, 2).ifEmpty { "0" }.toLong(),
                        field(fields, 3),
                        field(fields, 4).ifEmpty { "0" }.toLong(),
                        field(fields, 5).ifEmpty { "0" }.toLong(),
                        field(fields, 6),
                    )
                    sink.println("err: -")
                }

                "write" -> {
                    val index2 = field(fields, 1).toInt()
                    val count = field(fields, 2).toInt()
                    val length = field(fields, 3).toLong()
                    declared[index2] = length
                    val sinkStream = handles[index2].wrap(ByteArrayOutputStream())
                    sinkStream.write(ByteArray(count) { 'x'.code.toByte() })
                    sink.println("written: $count")
                }

                "complete", "abort" -> {
                    val index2 = field(fields, 1).toInt()
                    val request = didRequest("none", "")
                    handles[index2].complete(
                        request,
                        declared[index2].takeIf { it >= 0 },
                        aborted = op == "abort",
                    )
                    sink.println("declared: ${if (declared[index2] < 0) "-" else declared[index2]}")
                }

                "retention" -> report(sink) {
                    store.setRetention(field(fields, 1), field(fields, 2).ifEmpty { "0" }.toInt())
                    sink.println("err: -")
                }

                "clear" -> report(sink) { sink.println("removed: ${store.clear(field(fields, 1))}") }
                "delete" -> report(sink) {
                    sink.println("removed: ${store.delete(field(fields, 1), parseIds(field(fields, 2)))}")
                }
                "markstale" -> {
                    store.markStaleRunning()
                    sink.println("err: -")
                }

                "http" -> httpStep(sink, api, fields)
                else -> throw IllegalStateException("未知步骤: $op")
            }
        } catch (e: Exception) {
            sink.println("err: ${e.message}")
            failures++
        }
    }

    sink.flush()
    if (failures > 0) {
        System.err.println("有 $failures 个步骤抛异常")
        exitProcess(1)
    }
    if (!selfCheck()) exitProcess(1)
}

// ---- 步骤 ----

/** 预期内的失败（参数校验、越界等）：与 Go 的 `err: %v` 同一行格式，不计入失败数 */
private inline fun report(sink: PrintStream, block: () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        sink.println("err: ${e.message}")
    }
}

private fun dump(sink: PrintStream, store: DownloadStore, recorder: DownloadRecorder, did: String) {
    sink.println("active: ${recorder.activeCount(did)}")
    val retention = try {
        store.retention(did).toString()
    } catch (e: Exception) {
        "err ${e.message}"
    }
    sink.println("retention: $retention")
    for (record in store.load(did, 0)) {
        sink.println("rec: ${normalize(recordText(record))}")
    }
}

private fun httpStep(sink: PrintStream, api: DownloadsApi, fields: List<String>) {
    val method = field(fields, 1)
    val mode = field(fields, 2)
    val did = field(fields, 3)
    var target = field(fields, 4)
    val headers = HashMap<String, List<String>>()
    when (mode) {
        "header" -> headers["x-device-id"] = listOf(did)
        "query" -> target += "?did=$did"
        "invalid" -> headers["x-device-id"] = listOf("XYZ123")
        "fallback" -> {
            headers["x-device-id"] = listOf("XYZ123")
            target += "?did=$did"
        }
    }
    val body = unb64Bytes(field(fields, 5))
    val request = HttpRequest(method, target, "HTTP/1.1", headers)
    request.keepAlive = true
    request.contentLength = body.size.toLong()
    request.body = ByteArrayInputStream(body)
    val out = ByteArrayOutputStream()
    val response = HttpResponse(out, request, ByteArrayInputStream(ByteArray(0)), Socket())
    api.serve(request, response)
    response.finish()

    val parsed = parse(out.toByteArray())
    val text = normalize(String(parsed.entity, StandardCharsets.UTF_8).removeSuffix("\n"))
    sink.println("status: ${parsed.status}")
    sink.println("content-type: ${dash(parsed.headers["content-type"])}")
    sink.println("cache-control: ${dash(parsed.headers["cache-control"])}")
    // 实体里的时间戳两边长度不同（Go 带纳秒、Kotlin 固定整秒），比「成帧方式 + 归一化后的字节数」
    sink.println("framing: ${framing(parsed)}")
    sink.println("body-length: ${text.toByteArray(StandardCharsets.UTF_8).size}")
    sink.println("x-content-type-options: ${dash(parsed.headers["x-content-type-options"])}")
    sink.println("body: $text")
}

private fun framing(parsed: ParsedResponse): String = when {
    parsed.headers["transfer-encoding"] == "chunked" -> "chunked"
    parsed.headers.containsKey("content-length") -> "length"
    else -> "close"
}

/**
 * Kotlin 专用自检：保留条数设置损坏时读取必须报错（Go 侧没有公开接口能写坏这个键，
 * 因此这条只能在 Kotlin 侧按同一语义自检）。
 */
private fun selfCheck(): Boolean {
    val db = MemoryDownloadDb()
    val store = DownloadStore(db)
    db.open("00112233445566778899").put(
        DownloadStore.RETENTION_KEY,
        "abc".toByteArray(StandardCharsets.UTF_8),
    )
    val message = try {
        store.retention("00112233445566778899")
        return false.also { System.err.println("[selfcheck] 损坏的保留条数应报错") }
    } catch (e: IllegalStateException) {
        e.message
    }
    if (message != DownloadStore.RETENTION_CORRUPT) {
        System.err.println("[selfcheck] 报错文案不符: $message")
        return false
    }
    println("[selfcheck] 保留条数损坏：读取报错「$message」")
    return true
}

// ---- 辅助 ----

private fun didRequest(mode: String, did: String): HttpRequest {
    val headers = HashMap<String, List<String>>()
    var target = "/share/x"
    when (mode) {
        "header" -> headers["x-device-id"] = listOf(did)
        "query" -> target += "?did=$did"
        "invalid" -> headers["x-device-id"] = listOf("XYZ123")
        "fallback" -> {
            headers["x-device-id"] = listOf("XYZ123")
            target += "?did=$did"
        }
    }
    val request = HttpRequest("GET", target, "HTTP/1.1", headers)
    request.keepAlive = true
    request.body = ByteArrayInputStream(ByteArray(0))
    return request
}

private fun recordText(record: DownloadRecord): String {
    val files = if (record.files.isEmpty()) {
        "-"
    } else {
        record.files.joinToString(";") { "${it.name}:${it.size}:${it.modified}" }
    }
    return "${record.id}|${record.kind}|${record.name}|${record.count}|${record.total}|${record.bytes}|" +
        "${record.started}|${record.ended}|${record.status}|$files"
}

private fun parseFiles(spec: String): List<DownloadFileEntry> {
    if (spec.isEmpty()) return emptyList()
    val files = ArrayList<DownloadFileEntry>()
    for (part in spec.split(";")) {
        val pieces = part.split(":", limit = 3)
        if (pieces.size < 2) continue
        files.add(DownloadFileEntry(pieces[0], pieces[1].toLong(), if (pieces.size > 2) pieces[2] else ""))
    }
    return files
}

private fun parseTransferFiles(spec: String): List<TransferFile> =
    parseFiles(spec).map { TransferFile(it.name, it.size, it.modified) }

private fun parseIds(text: String): List<Long> {
    if (text.isEmpty()) return emptyList()
    return text.split(",").map { it.toLong() }
}

private val STAMP = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})""")

private fun normalize(text: String): String = STAMP.replace(text, "TS")

private fun field(fields: List<String>, index: Int): String = if (index < fields.size) fields[index] else ""

private fun unb64(text: String): String = String(unb64Bytes(text), StandardCharsets.UTF_8)

private fun unb64Bytes(text: String): ByteArray =
    if (text.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)

private fun dash(text: String?): String = if (text.isNullOrEmpty()) "-" else text

private class ParsedResponse(val status: Int, val headers: Map<String, String>, val entity: ByteArray)

/** 走真实响应写入路径：HttpResponse 写出状态行、头与分块，再由这里把报文拆回来 */
private fun parse(raw: ByteArray): ParsedResponse {
    val headEnd = indexOf(raw, CRLF2)
    if (headEnd < 0) throw IllegalStateException("响应没有头部结束标记")
    val head = String(raw, 0, headEnd, StandardCharsets.ISO_8859_1).split("\r\n")
    val status = head[0].split(" ")[1].toInt()
    val headers = LinkedHashMap<String, String>()
    for (line in head.drop(1)) {
        val colon = line.indexOf(':')
        if (colon <= 0) continue
        headers[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
    }
    val rest = raw.copyOfRange(headEnd + CRLF2.size, raw.size)
    val entity = if (headers["transfer-encoding"] == "chunked") dechunk(rest) else rest
    return ParsedResponse(status, headers, entity)
}

private fun dechunk(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    var i = 0
    while (true) {
        val lineEnd = indexOf(data, CRLF, i)
        if (lineEnd < 0) throw IllegalStateException("分块头截断")
        val size = String(data, i, lineEnd - i, StandardCharsets.US_ASCII).toInt(16)
        i = lineEnd + CRLF.size
        if (size == 0) break
        out.write(data, i, size)
        i += size + CRLF.size
    }
    return out.toByteArray()
}

private fun indexOf(data: ByteArray, needle: ByteArray, from: Int = 0): Int {
    outer@ for (i in from..data.size - needle.size) {
        for (j in needle.indices) {
            if (data[i + j] != needle[j]) continue@outer
        }
        return i
    }
    return -1
}

private val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
private val CRLF2 = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
