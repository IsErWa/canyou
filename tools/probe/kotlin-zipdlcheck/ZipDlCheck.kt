// ZipApi 的对拍探针：读 gozipdl 生成的用例清单，把同一组请求打给 Kotlin 实现，
// 打印与 Go oracle 完全相同的文本格式（=== 名称 / status / 各响应头 / body-length /
// body-sha256 / zip 条目清单 / 下载记录），由 scripts/check-zipdl.ps1 逐行比对。
//
// 刻意走 ZipApi.serve（而不是内部函数），连响应头、Content-Length 与分块成帧一起验证；
// 记账用一个只在本进程内统计的 TransferTracker —— 它的输入输出与 PC 版
// DownloadRecorder + storage 落库后的记录同构（kind/name/count/total/bytes/status/files），
// 因此能逐字段对齐。真正的 SQLite 落库在 A2-9 补齐。
package probe

import com.iserwa.canyou.api.Transfer
import com.iserwa.canyou.api.TransferFile
import com.iserwa.canyou.api.TransferTracker
import com.iserwa.canyou.api.ZipApi
import com.iserwa.canyou.api.deviceIdOf
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.system.exitProcess

/** Go 侧 `zipEntryFiles` 用 `info.ModTime()`；夹具与探针都按整秒给时间 */
private const val PROBE_CLOCK = 1700000000000L

/**
 * Windows 下 Go 给普通文件的权限位是 0666，写进 zip 中央目录的 external attributes。
 * Android 实机没有这个信息，ZipApi 默认 0644；对拍时按平台注入才能逐字节一致。
 */
private const val WINDOWS_PERM = 0x1B6

private val STAMP = Regex("Canyou-\\d{8}-\\d{6}\\.zip")

fun main(args: Array<String>) {
    val manifest = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/zipcases.txt")
    if (!manifest.isFile) {
        System.err.println("找不到用例清单: $manifest")
        exitProcess(2)
    }
    val lines = manifest.readLines(StandardCharsets.UTF_8)
    val rootLine = lines.firstOrNull { it.startsWith("# root=") }
    if (rootLine == null) {
        System.err.println("清单缺少 root 行")
        exitProcess(2)
    }
    val root = File(rootLine.removePrefix("# root="))

    // 直接写 UTF-8 文件：CJK 文件名若经控制台编码往返（尤其 PS 5.1 的 GBK）会与 Go 侧对不上
    val sink = if (args.size > 1) PrintStream(File(args[1]), "UTF-8") else System.out

    var failures = 0
    for (line in lines) {
        if (line.isBlank() || line.startsWith("#")) continue
        val parts = line.split("\t")
        if (parts.size != 6) {
            System.err.println("清单行格式不对: $line")
            failures++
            continue
        }
        val name = parts[0]
        val method = parts[1]
        val store = parts[2] == "store"
        val target = decode(parts[3])
        val body = Base64.getDecoder().decode(parts[4])
        val didHeader = decode(parts[5])

        val tracker = ProbeTracker()
        val api = ZipApi(
            root = root,
            storeEnabled = { store },
            recorder = tracker,
            permOf = { WINDOWS_PERM },
            clock = { PROBE_CLOCK },
        )
        val response = try {
            roundTrip(api, method, target, body, didHeader)
        } catch (e: Exception) {
            System.err.println("=== $name 抛异常: $e")
            e.printStackTrace()
            failures++
            continue
        }

        sink.println("=== $name")
        sink.println("status: ${response.status}")
        sink.println("content-type: ${dash(response.headers["content-type"])}")
        sink.println("content-disposition: ${normalizeStamp(dash(response.headers["content-disposition"]))}")
        sink.println("content-length: ${dash(response.headers["content-length"])}")
        sink.println("x-content-type-options: ${dash(response.headers["x-content-type-options"])}")
        if (store) {
            sink.println("body-length: ${response.entity.size}")
            sink.println("body-sha256: ${sha256(response.entity)}")
        } else {
            // deflate 的压缩字节数由各自的 flate 实现决定，与 Go 不可能相等，只比条目结构
            sink.println("body-length: -")
            sink.println("body-sha256: -")
        }
        if (response.status == 200) {
            sink.println("zip: ${zipSummary(response.entity)}")
        }
        sink.println("record: ${tracker.line(store)}")
    }

    sink.flush()

    if (failures > 0) {
        System.err.println("有 $failures 个用例抛异常")
        exitProcess(1)
    }
}

private fun decode(text: String): String = String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8)

private fun dash(text: String?): String = if (text.isNullOrEmpty()) "-" else text

private fun normalizeStamp(text: String): String = STAMP.replace(text, "Canyou-STAMP.zip")

private fun sha256(data: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(data)
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xff
        sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
    }
    return sb.toString()
}

/**
 * 条目清单：名字|压缩方法|原始大小|CRC32。
 *
 * 特意不走 `java.util.zip.ZipInputStream`：它对「store + 数据描述符」的组合直接抛
 * `only DEFLATED entries can have EXT descriptor`，而 Go 写器（A0-1 已验证）对 store 条目
 * 同样写描述符。这里直接读中央目录，与 `zip.NewReader` 看到的字段一致。
 */
private fun zipSummary(data: ByteArray): String {
    var eocd = -1
    var at = data.size - 22
    while (at >= 0) {
        if (le32(data, at) == 0x06054b50L) {
            eocd = at
            break
        }
        at--
    }
    if (eocd < 0) return "ERR:no end record"
    val records = le16(data, eocd + 10)
    var offset = le32(data, eocd + 16).toInt()
    val parts = ArrayList<String>(records)
    repeat(records) {
        if (le32(data, offset) != 0x02014b50L) return "ERR:bad central directory"
        val method = le16(data, offset + 10)
        val crc = le32(data, offset + 16)
        val size = le32(data, offset + 24)
        val nameLen = le16(data, offset + 28)
        val extraLen = le16(data, offset + 30)
        val commentLen = le16(data, offset + 32)
        val name = String(data, offset + 46, nameLen, StandardCharsets.UTF_8)
        parts.add(name + "|" + method + "|" + size + "|" + String.format("%08x", crc))
        offset += 46 + nameLen + extraLen + commentLen
    }
    return parts.joinToString(";")
}

private fun le16(data: ByteArray, at: Int): Int =
    (data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8)

private fun le32(data: ByteArray, at: Int): Long =
    (data[at].toLong() and 0xff) or
        ((data[at + 1].toLong() and 0xff) shl 8) or
        ((data[at + 2].toLong() and 0xff) shl 16) or
        ((data[at + 3].toLong() and 0xff) shl 24)

private class ParsedResponse(val status: Int, val headers: Map<String, String>, val entity: ByteArray)

/** 走真实响应写入路径：HttpResponse 写出状态行、头与分块，再由这里把报文拆回来 */
private fun roundTrip(
    api: ZipApi,
    method: String,
    target: String,
    body: ByteArray,
    didHeader: String,
): ParsedResponse {
    val headers = HashMap<String, List<String>>()
    headers["content-type"] = listOf("application/x-www-form-urlencoded")
    if (didHeader.isNotEmpty()) {
        headers["x-device-id"] = listOf(didHeader)
    }
    val out = ByteArrayOutputStream()
    val request = HttpRequest(method, target, "HTTP/1.1", headers)
    request.body = ByteArrayInputStream(body)
    val response = HttpResponse(out, request, ByteArrayInputStream(ByteArray(0)), Socket())
    api.serve(request, response)
    response.finish()
    return parse(out.toByteArray())
}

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

private val HEX = "0123456789abcdef".toCharArray()
private val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
private val CRLF2 = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

/**
 * 只在本进程内统计的记账器：语义照 `DownloadRecorder.Begin` / `countingWriter` / `Complete`。
 * 没有合法设备指纹时不登记（返回 null），与 PC 版一致。
 */
private class ProbeTracker : TransferTracker {

    private var snapshot: Snapshot? = null

    override fun begin(
        request: HttpRequest,
        kind: String,
        name: String,
        files: List<TransferFile>,
        count: Int,
        total: Long,
    ): Transfer? {
        if (deviceIdOf(request).isEmpty()) return null
        val state = Snapshot(kind, name, files, count, total)
        snapshot = state
        return Handle(state)
    }

    fun line(store: Boolean): String {
        val state = snapshot ?: return "none"
        val files = state.files.joinToString(";") { "${it.name}:${it.size}:${it.modified}" }
        val bytes = if (store) state.bytes.toString() else "-"
        return "${state.kind}|${normalizeStamp(state.name)}|${state.count}|${state.total}|$bytes|${state.status}|$files"
    }

    private class Snapshot(
        val kind: String,
        val name: String,
        val files: List<TransferFile>,
        val count: Int,
        /** 对应 `countingWriter.captureHeader`：响应声明了长度就以它为准覆盖 */
        var total: Long,
    ) {
        var bytes = 0L
        var status = "done"
        var completed = false
    }

    private class Handle(private val state: Snapshot) : Transfer {

        override fun wrap(out: OutputStream): OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                out.write(b)
                state.bytes++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                state.bytes += len
            }

            override fun flush() {
                out.flush()
            }
        }

        override fun complete(request: HttpRequest, declaredLength: Long?, aborted: Boolean) {
            if (state.completed) return
            state.completed = true
            // 探针里的请求不会被取消，真实实现按上下文/写失败判 aborted
            state.status = if (aborted || request.aborted) "aborted" else "done"
            if (declaredLength != null && declaredLength >= 0) state.total = declaredLength
        }
    }
}
