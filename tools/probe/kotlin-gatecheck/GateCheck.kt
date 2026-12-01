// 门禁与设备规则的对拍探针：读 gogate 生成的步骤清单，把同一串步骤交给 Kotlin 实现
// （GateApi + DeviceRules + MemoryDeviceStore），打印与 Go oracle 完全相同的文本，
// 由 scripts/check-gate.ps1 逐行比对。
//
// 步骤清单由 Go 侧先执行再写盘，两边跑的是同一份用例，不存在「各写一套」的分叉风险。
// 随机头像色只比区间、授权时间统一归一化成 TS；密码页只比「走了密码页」这一条。
package probe

import com.iserwa.canyou.api.GateApi
import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.HttpServer
import com.iserwa.canyou.store.MemoryDeviceStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val cases = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/gatecases.txt")
    if (!cases.isFile) {
        System.err.println("找不到用例清单: $cases")
        exitProcess(2)
    }
    // 直接写 UTF-8 文件：CJK 名称若经控制台编码往返（尤其 PS 5.1 的 GBK）会与 Go 侧对不上
    val sink = if (args.size > 1) PrintStream(File(args[1]), "UTF-8") else System.out

    val devices = MemoryDeviceStore()
    var rendered = 0
    val gate = GateApi(devices, "probe") {
        rendered++
        "\u0000PAGE".toByteArray(StandardCharsets.UTF_8)
    }
    var next = 0
    val nextHandler = HttpServer.Handler { _, response ->
        next++
        response.header("Content-Type", "text/plain; charset=utf-8")
        response.write("next".toByteArray(StandardCharsets.UTF_8))
    }
    val wrapped = gate.wrap(nextHandler)

    var failures = 0
    val lines = cases.readLines(StandardCharsets.UTF_8)
    for ((index, line) in lines.withIndex()) {
        if (line.isEmpty()) continue
        val fields = line.split("\t")
        val op = fields[0]
        val arg = when {
            op == "req" && fields.size > 2 -> "${field(fields, 1)} ${field(fields, 2)}"
            else -> field(fields, 1)
        }
        sink.println("=== %02d %s %s".format(index, op, arg))
        try {
            when (op) {
                "pwd" -> gate.setPasswordHash(hashPassword(unb64(arg)))
                "rule" -> rule(sink, fields)
                "req" -> request(sink, wrapped, fields) { next }
                "dump" -> dump(sink, devices, field(fields, 1))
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
    if (rendered == 0) {
        System.err.println("[selfcheck] 没有任何请求走到密码页")
        exitProcess(1)
    }
}

// ---- 步骤 ----

private fun rule(sink: PrintStream, fields: List<String>) {
    val kind = field(fields, 1)
    // 地址是原样文本，不经过 base64（可能含 ':'）；randomcolor 无参数
    when (kind) {
        "peerip" -> {
            sink.println("value ${b64(DeviceRules.peerIp(field(fields, 2)))}")
            return
        }

        "randomcolor" -> {
            sink.println("value ${colorBand(DeviceRules.randomAvatarColor())}")
            return
        }
    }
    val arg = unb64(field(fields, 2))
    when (kind) {
        "validname" -> sink.println("value ${DeviceRules.validName(arg)}")
        "validid" -> sink.println("value ${DeviceRules.validId(arg)}")
        "validtheme" -> sink.println("value ${DeviceRules.validTheme(arg)}")
        "sanitize" -> sink.println("value ${b64(DeviceRules.sanitizeName(arg))}")
        "withiptail" -> sink.println("value ${b64(DeviceRules.withIpTail(arg, field(fields, 3)))}")
        else -> throw IllegalStateException("未知规则: $kind")
    }
}

private fun request(
    sink: PrintStream,
    wrapped: HttpServer.Handler,
    fields: List<String>,
    nextCount: () -> Int,
) {
    val method = field(fields, 1)
    val target = field(fields, 2)
    val headers = HashMap<String, List<String>>()
    val accept = field(fields, 3)
    val upgrade = field(fields, 4)
    val didHeader = field(fields, 5)
    val remote = field(fields, 6)
    if (accept != "-") headers["accept"] = listOf(accept)
    if (upgrade != "-") headers["upgrade"] = listOf(upgrade)
    if (didHeader != "-") headers["x-device-id"] = listOf(didHeader)

    val body = unb64Bytes(field(fields, 7))
    val request = HttpRequest(method, target, "HTTP/1.1", headers)
    request.keepAlive = true
    request.contentLength = body.size.toLong()
    request.body = ByteArrayInputStream(body)
    request.remoteAddr = remote

    val out = ByteArrayOutputStream()
    val response = HttpResponse(out, request, ByteArrayInputStream(ByteArray(0)), Socket())
    val nextBefore = nextCount()
    wrapped.handle(request, response)
    response.finish()

    val parsed = parse(out.toByteArray())
    val contentType = parsed.headers["content-type"]
    sink.println("status ${parsed.status}")
    sink.println("ct ${dash(contentType)}")
    sink.println("cc ${dash(parsed.headers["cache-control"])}")
    if (contentType != null && contentType.startsWith("text/html")) {
        // 密码页由真实模板渲染，两端内容不可能一致：只比「确实走了密码页」这一条
        sink.println("body PAGE")
    } else {
        sink.println("body ${b64(String(parsed.entity, StandardCharsets.UTF_8))}")
    }
    sink.println("next ${if (nextCount() > nextBefore) 1 else 0}")
}

private fun dump(sink: PrintStream, devices: MemoryDeviceStore, spec: String) {
    val ids = devices.allowedIds().sorted()
    sink.println("allowed ${dash(ids.joinToString(","))}")
    for (did in spec.split(",")) {
        val record = devices.info(did)
        if (record == null) {
            sink.println("row $did -")
            continue
        }
        sink.println(
            "row $did id=${record.id} name=${dash(b64(record.name))} theme=${dash(record.theme)} " +
                "color=${colorBand(record.color)} auth=${stamp(record.authorizedAt)}",
        )
    }
}

// ---- 辅助 ----

private fun hashPassword(password: String): String {
    if (password.isEmpty()) return ""
    return GateApi.hex(MessageDigest.getInstance("SHA-256").digest(password.toByteArray(StandardCharsets.UTF_8)))
}

/** 随机底色归一到「范围」：两边随机源不同，只比区间 */
private fun colorBand(color: Int): String =
    if (color in 0 until DeviceRules.AVATAR_COLORS) "auto" else "out:$color"

private val STAMP = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})""")

private fun stamp(text: String): String {
    if (text.isEmpty()) return "-"
    return dash(STAMP.replace(text, "TS"))
}

private fun field(fields: List<String>, index: Int): String = if (index < fields.size) fields[index] else ""

private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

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
