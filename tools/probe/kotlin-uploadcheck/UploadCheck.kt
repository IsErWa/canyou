// UploadApi 的对拍探针：读 goupload 生成的用例清单，把同一组请求交给 Kotlin 实现，
// 打印与 Go oracle 完全相同的文本（=== 名称 / 状态 / 各响应头 / JSON 实体 / 落盘目录清单），
// 由 scripts/check-upload.ps1 逐行比对。
//
// 刻意走 UploadApi.serve（而不是内部函数），连响应头、Content-Length 与分块成帧一起验证。
// 额外做一组 Kotlin 专用自检：把 maxBytes 调小，验证「解析中途超限」也是 413 + Connection: close
// 且不留临时文件 —— Go 侧无法在不真灌 2 GB 的前提下触发这条路径（STATUS.md K-12）。
package probe

import com.iserwa.canyou.api.UploadApi
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.LimitedStream
import com.iserwa.canyou.net.tooMuchUnread
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.system.exitProcess

/** 与 goupload 里 `maxUploadBytes + 1` 完全一致：裸 socket 用例只声明长度、不发实体 */
private const val OVERSIZE_DECLARED = 2L * 1024 * 1024 * 1024 + 1

/** 自检用的缩小上限：让一个小请求体就能越过它 */
private const val SELF_MAX_BYTES = 64L

fun main(args: Array<String>) {
    val manifest = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/uploadcases.txt")
    if (!manifest.isFile) {
        System.err.println("找不到用例清单: $manifest")
        exitProcess(2)
    }
    val workRoot = File(manifest.parentFile, "uploadkt")
    workRoot.deleteRecursively()
    workRoot.mkdirs()
    val tempDir = File(workRoot, "tmp").apply { mkdirs() }

    // 直接写 UTF-8 文件：CJK 文件名若经控制台编码往返（尤其 PS 5.1 的 GBK）会与 Go 侧对不上
    val sink = if (args.size > 1) PrintStream(File(args[1]), "UTF-8") else System.out

    var failures = 0
    for (line in manifest.readLines(StandardCharsets.UTF_8)) {
        if (line.isBlank() || line.startsWith("#")) continue
        val parts = line.split("\t")
        if (parts.size != 7) {
            System.err.println("清单行格式不对: $line")
            failures++
            continue
        }
        val name = parts[0]
        val method = parts[1]
        val contentType = parts[2]
        val body = Base64.getDecoder().decode(parts[3])
        val preload = String(Base64.getDecoder().decode(parts[4]), StandardCharsets.UTF_8)
        val raw = parts[5] == "raw"
        val noUploadDir = parts[6].toBoolean()

        val dir = if (noUploadDir) null else File(workRoot, "uploads/$name").apply { mkdirs() }
        if (dir != null) {
            for (entry in preload.split("\n")) {
                if (entry.isEmpty()) continue
                val tab = entry.indexOf('\t')
                if (tab < 0) continue
                File(dir, entry.substring(0, tab)).writeText(entry.substring(tab + 1), StandardCharsets.UTF_8)
            }
        }

        val api = UploadApi(uploadDir = dir, tempDir = tempDir)
        val response = try {
            roundTrip(api, method, contentType, body, raw)
        } catch (e: Exception) {
            System.err.println("=== $name 抛异常: $e")
            e.printStackTrace()
            failures++
            continue
        }

        sink.println("=== $name")
        sink.println("status: ${response.status}")
        sink.println("content-type: ${dash(response.headers["content-type"])}")
        sink.println("content-length: ${dash(response.headers["content-length"])}")
        sink.println("connection: ${dash(response.headers["connection"])}")
        sink.println("body: ${dash(String(response.entity, StandardCharsets.UTF_8))}")
        sink.println("files: ${listing(dir)}")
    }

    sink.flush()
    if (failures > 0) {
        System.err.println("有 $failures 个用例抛异常")
        exitProcess(1)
    }
    if (!selfCheck(tempDir)) exitProcess(1)
}

/**
 * 解析中途越限：Go 的 `MaxBytesReader` 命中后 `requestTooLarge()` 会发 `Connection: close`，
 * 这条路径在 Go 侧需要真灌 2 GB 才走得到，因此只在 Kotlin 侧按同一语义自检。
 *
 * 必须把声明长度置为 -1（分块请求）才能走到解析阶段：声明长度一旦超过上限，会在
 * `request.ContentLength > maxUploadBytes` 就提前返回，根本不会读实体。
 */
private fun selfCheck(tempDir: File): Boolean {
    val dir = File(tempDir.parentFile, "selfcheck").apply { mkdirs() }
    val body = ("--" + BOUNDARY + "\r\n" +
        "Content-Disposition: form-data; name=\"file\"; filename=\"big.bin\"\r\n" +
        "Content-Type: application/octet-stream\r\n\r\n" +
        "x".repeat(4096) + "\r\n--" + BOUNDARY + "--\r\n").toByteArray(StandardCharsets.UTF_8)
    val api = UploadApi(uploadDir = dir, tempDir = tempDir, maxBytes = SELF_MAX_BYTES)
    val response = roundTrip(api, "POST", "multipart/form-data; boundary=$BOUNDARY", body, false, declaredLength = -1L)

    val problems = ArrayList<String>()
    if (response.status != 413) problems.add("status=${response.status} 应为 413")
    if (response.headers["connection"] != "close") problems.add("缺少 Connection: close")
    val expected = "{\"ok\":false,\"message\":\"上传解析失败或文件过大\",\"saved\":null,\"failed\":null}\n"
    if (String(response.entity, StandardCharsets.UTF_8) != expected) problems.add("实体不匹配: ${String(response.entity, StandardCharsets.UTF_8)}")
    val left = dir.listFiles()?.size ?: 0
    if (left != 0) problems.add("上传目录残留 $left 个文件")
    if (tempDir.listFiles()?.isNotEmpty() == true) problems.add("临时目录残留: ${tempDir.list()?.joinToString()}")

    if (problems.isEmpty()) {
        println("[selfcheck] 解析中途越限：413 + Connection: close，无残留")
        return true
    }
    for (problem in problems) System.err.println("[selfcheck] $problem")
    return false
}

private class ParsedResponse(val status: Int, val headers: Map<String, String>, val entity: ByteArray)

/** 走真实响应写入路径：HttpResponse 写出状态行、头与分块，再由这里把报文拆回来 */
private fun roundTrip(
    api: UploadApi,
    method: String,
    contentType: String,
    body: ByteArray,
    rawOversize: Boolean,
    declaredLength: Long = body.size.toLong(),
): ParsedResponse {
    val headers = HashMap<String, List<String>>()
    if (contentType.isNotEmpty()) headers["content-type"] = listOf(contentType)
    val out = ByteArrayOutputStream()
    val request = HttpRequest(method, "/upload", "HTTP/1.1", headers)
    // 真实服务端按「HTTP/1.1 且无 Connection: close」置为 keep-alive；探针直接构造请求必须自己补上，
    // 否则响应会无条件带 Connection: close，与 Go 侧对不上。
    request.keepAlive = true
    request.contentLength = if (rawOversize) OVERSIZE_DECLARED else declaredLength
    // 与 HttpServer 一致：声明了长度的请求体包一层 LimitedStream，服务端才能算「未读剩多少」
    val input = if (rawOversize) ByteArray(0).inputStream() else ByteArrayInputStream(body)
    request.body = if (request.contentLength >= 0) LimitedStream(input, request.contentLength) else input
    val response = HttpResponse(out, request, ByteArrayInputStream(ByteArray(0)), Socket())
    api.serve(request, response)
    // 服务端在落头前的判定：未读请求体超过 256 KiB 就不能保持连接
    if (!response.committed && tooMuchUnread(request)) response.closeAfter = true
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

/** 落盘目录清单：名字|大小|内容 sha256 前 8 位，按 **UTF-8 字节序**（Go 的 os.ReadDir 就这个顺序） */
private fun listing(dir: File?): String {
    val children = dir?.listFiles() ?: return "-"
    if (children.isEmpty()) return "-"
    children.sortWith { a, b -> compareBytes(a.name, b.name) }
    return children.joinToString(";") { file ->
        if (file.isDirectory) {
            file.name + "|dir"
        } else {
            file.name + "|" + file.length() + "|" + sha256(file.readBytes()).take(8)
        }
    }
}

private fun compareBytes(a: String, b: String): Int {
    val x = a.toByteArray(StandardCharsets.UTF_8)
    val y = b.toByteArray(StandardCharsets.UTF_8)
    val common = minOf(x.size, y.size)
    for (i in 0 until common) {
        val diff = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
        if (diff != 0) return diff
    }
    return x.size - y.size
}

private fun sha256(data: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(data)
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xff
        sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
    }
    return sb.toString()
}

private fun dash(text: String?): String = if (text.isNullOrEmpty()) "-" else text

private const val BOUNDARY = "----probeuploadboundary"

private val HEX = "0123456789abcdef".toCharArray()
private val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
private val CRLF2 = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
