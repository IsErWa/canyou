// ListApi 的对拍探针：读 golist 生成的用例清单，把同一组请求打给 Kotlin 实现，
// 打印与 Go oracle 完全相同的文本格式（=== 名称 / status / content-type /
// cache-control / body-b64），由 scripts/check-list.ps1 逐行比对。
//
// 这里刻意走 ListApi.serve（而不是直接调 respond），连响应头与分块成帧一起验证：
// 和线上路径多共用一段代码，就少一处「测试过了线上不过」。
package probe

import com.iserwa.canyou.api.GoJsonWriter
import com.iserwa.canyou.api.ListApi
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.system.exitProcess

/** 文件名里放不进去的字符（Windows 禁用 < > "），直接对字符串比对 JSON 转义；须与 golist 的 escapes 一致 */
private val ESCAPES = listOf(
    "<>&",
    "\u2028\u2029",
    "q\"b\\s",
    "tab\tnl\r\n",
    "ctrl\u0001\u001f\u007f",
    "中文 😀",
    "\ufeffbom",
)

fun main(args: Array<String>) {
    val manifest = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/listcases.txt")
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
    val api = ListApi(File(rootLine.removePrefix("# root=")))

    var failures = 0
    for (line in lines) {
        if (line.isBlank() || line.startsWith("#")) continue
        val parts = line.split("\t")
        if (parts.size != 3) {
            System.err.println("清单行格式不对: $line")
            failures++
            continue
        }
        val name = parts[0]
        val method = parts[1]
        val body = Base64.getDecoder().decode(parts[2])

        val response = try {
            roundTrip(api, method, body)
        } catch (e: Exception) {
            System.err.println("=== $name 抛异常: $e")
            e.printStackTrace()
            failures++
            continue
        }
        println("=== $name")
        println("status: ${response.status}")
        println("content-type: ${response.headers["content-type"] ?: ""}")
        println("cache-control: ${response.headers["cache-control"] ?: ""}")
        println("body-b64: ${Base64.getEncoder().encodeToString(response.entity)}")
    }

    for ((i, text) in ESCAPES.withIndex()) {
        val json = GoJsonWriter()
        json.beginObject()
        json.name("v")
        json.value(text)
        json.endObject()
        // 这里对照的是 json.Marshal：没有 Encoder 末尾那个换行
        println("=== escape:$i")
        println("body-b64: ${Base64.getEncoder().encodeToString(json.toByteArray())}")
    }

    if (failures > 0) {
        System.err.println("有 $failures 个用例抛异常")
        exitProcess(1)
    }
}

private class ParsedResponse(val status: Int, val headers: Map<String, String>, val entity: ByteArray)

/** 走真实响应写入路径：HttpResponse 写出状态行、头与分块，再由这里把报文拆回来 */
private fun roundTrip(api: ListApi, method: String, body: ByteArray): ParsedResponse {
    val out = ByteArrayOutputStream()
    val request = HttpRequest(method, "/api/list", "HTTP/1.1", emptyMap())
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

private val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
private val CRLF2 = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
