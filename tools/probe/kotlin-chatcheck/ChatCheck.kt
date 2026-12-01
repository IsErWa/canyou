// 聊天的对拍探针：读 gochat 生成的步骤清单，把同一串步骤交给 Kotlin 实现
// （ChatManager + ChatRoom + SqliteMessageStore 的内存替身 + HttpServer + WsConn），
// 打印与 Go oracle 完全相同的文本，由 scripts/check-chat.ps1 逐行比对。
//
// 客户端刻意是**另一份**最小原始实现（java.net.Socket + 手写帧），不复用 WsConn：
// 这样服务端的成帧与握手是被一个独立实现的客户端验证的，而不是自己验证自己。
package probe

import com.iserwa.canyou.chat.ChatManager
import com.iserwa.canyou.net.HttpServer
import com.iserwa.canyou.store.MemoryDeviceStore
import com.iserwa.canyou.store.MemoryMessageStore
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.system.exitProcess

private const val OP_TEXT = 0x1
private const val OP_BINARY = 0x2
private const val OP_CLOSE = 0x8
private const val OP_PING = 0x9
private const val OP_PONG = 0xA

private class Peer(val socket: Socket) {
    val input: InputStream = BufferedInputStream(socket.getInputStream(), 16 * 1024)
}

private class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

private class Probe(private val out: PrintStream, private val host: String) {

    private val peers = LinkedHashMap<String, Peer>()

    fun printf(text: String) {
        out.print(text)
        out.flush()
    }

    fun dial(fields: List<String>) {
        val name = fields[1]
        val method = fields[2]
        val target = unb64(fields[3])
        val headers = unb64(fields[4])

        val socket = Socket()
        try {
            socket.connect(InetSocketAddress("127.0.0.1", host.substringAfterLast(':').toInt()), 5000)
        } catch (e: Exception) {
            printf("$name dial-error ${e.message}\n")
            return
        }
        val peer = Peer(socket)
        peers[name] = peer

        val request = StringBuilder()
        request.append(method).append(' ').append(target).append(" HTTP/1.1\r\n")
        for (line in headers.split("\n")) {
            if (line.isEmpty()) continue
            val at = line.indexOf(": ")
            if (at < 0) continue
            request.append(line, 0, at).append(": ")
                .append(line.substring(at + 2).replace("{host}", host)).append("\r\n")
        }
        request.append("\r\n")
        socket.soTimeout = 5000
        socket.getOutputStream().apply {
            write(request.toString().toByteArray(StandardCharsets.UTF_8))
            flush()
        }

        val (status, head, body) = readResponse(peer)
        printf("$name status $status\n")
        printf("$name hdr accept ${dash(b64(head["sec-websocket-accept"] ?: ""))}\n")
        printf("$name hdr upgrade ${dash(b64(head["upgrade"] ?: ""))}\n")
        printf("$name hdr connection ${dash(b64(head["connection"] ?: ""))}\n")
        printf("$name hdr version ${dash(b64(head["sec-websocket-version"] ?: ""))}\n")
        printf("$name hdr cache-control ${dash(b64(head["cache-control"] ?: ""))}\n")
        printf("$name hdr content-type ${dash(b64(head["content-type"] ?: ""))}\n")
        printf("$name hdr nosniff ${dash(b64(head["x-content-type-options"] ?: ""))}\n")
        printf("$name hdr content-length ${dash(b64(head["content-length"] ?: ""))}\n")
        printf("$name body ${dash(b64(String(body, StandardCharsets.UTF_8)))}\n")

        if (status != 101) {
            socket.close()
            peers.remove(name)
        }
    }

    private fun readResponse(peer: Peer): Triple<Int, Map<String, String>, ByteArray> {
        val head = LinkedHashMap<String, String>()
        val statusLine = readLine(peer.input) ?: return Triple(0, head, ByteArray(0))
        val parts = statusLine.trimEnd('\r', '\n').split(" ", limit = 3)
        val status = parts.getOrNull(1)?.toIntOrNull() ?: 0
        while (true) {
            val line = readLine(peer.input) ?: break
            if (line.isEmpty()) break
            val at = line.indexOf(':')
            if (at <= 0) continue
            head[line.substring(0, at).trim().lowercase()] = line.substring(at + 1).trim()
        }
        var body = ByteArray(0)
        val length = head["content-length"]?.toIntOrNull() ?: 0
        if (length > 0) body = readN(peer.input, length)
        return Triple(status, head, body)
    }

    fun send(name: String, payload: ByteArray) {
        val peer = peers[name] ?: return
        peer.socket.getOutputStream().apply {
            write(maskFrame(OP_TEXT, payload))
            flush()
        }
    }

    fun raw(name: String, payload: ByteArray) {
        val peer = peers[name] ?: return
        peer.socket.getOutputStream().apply {
            write(payload)
            flush()
        }
    }

    fun close(name: String, code: Int) {
        val peer = peers[name] ?: return
        peer.socket.getOutputStream().apply {
            write(maskFrame(OP_CLOSE, byteArrayOf((code shr 8).toByte(), code.toByte())))
            flush()
        }
    }

    /** 读到 250ms 内没有新帧为止（第一帧等 250ms，后续等 100ms），与 gochat 完全同参 */
    fun drain(name: String) {
        val peer = peers[name]
        if (peer == null) {
            printf("$name none\n")
            return
        }
        var first = true
        while (true) {
            peer.socket.soTimeout = if (first) 250 else 100
            val frame = try {
                readFrame(peer.input)
            } catch (e: SocketTimeoutException) {
                if (first) printf("$name none\n")
                return
            } catch (e: Exception) {
                if (first) printf("$name none\n")
                return
            }
            first = false
            printFrame(name, frame)
        }
    }

    private fun printFrame(name: String, frame: Frame) {
        when (frame.opcode) {
            OP_TEXT -> printf("$name text ${b64(normalize(String(frame.payload, StandardCharsets.UTF_8)))}\n")
            OP_BINARY -> printf("$name bin ${frame.payload.size}\n")
            OP_CLOSE -> {
                val (code, reason) = closeInfo(frame.payload)
                printf("$name close $code ${dash(b64(reason))}\n")
            }

            OP_PING -> printf("$name ping ${dash(b64(String(frame.payload, StandardCharsets.UTF_8)))}\n")
            OP_PONG -> printf("$name pong ${dash(b64(String(frame.payload, StandardCharsets.UTF_8)))}\n")
            else -> printf("$name opcode ${frame.opcode} ${frame.payload.size}\n")
        }
    }
}

fun main(args: Array<String>) {
    val cases = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/chatcases.txt")
    if (!cases.isFile) {
        System.err.println("找不到用例清单: $cases")
        exitProcess(2)
    }
    // 直接写 UTF-8 文件：CJK 名称若经控制台编码往返（尤其 PS 5.1 的 GBK）会与 Go 侧对不上
    val sink = if (args.size > 1) PrintStream(FileOutputStream(args[1]), false, "UTF-8") else System.out

    val devices = MemoryDeviceStore()
    val manager = ChatManager(devices) { MemoryMessageStore(devices = devices) }
    val server = HttpServer(0, { request, response -> manager.serveWebSocket(request, response) }, host = "127.0.0.1")
    server.start()
    val host = "127.0.0.1:${server.port}"

    val probe = Probe(sink, host)
    for (line in cases.readLines(StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue
        probe.printf("# $line\n")
        val fields = line.split("\t")
        try {
            when (fields[0]) {
                "enable" -> manager.enable()
                "disable" -> manager.disable()
                "dial" -> probe.dial(fields)
                "send" -> probe.send(fields[1], unb64Bytes(fields[2]))
                "raw" -> probe.raw(fields[1], unb64Bytes(fields[2]))
                "close" -> probe.close(fields[1], fields[2].toInt())
                "drain" -> probe.drain(fields[1])
                else -> probe.printf("fatal 未知步骤 ${fields[0]}\n")
            }
        } catch (e: Exception) {
            probe.printf("fatal ${fields[0]} ${e.message}\n")
        }
    }
    sink.flush()
    server.close()
}

// ---- 帧层（客户端方向）----

private fun readFrame(input: InputStream): Frame {
    val b0 = input.read()
    if (b0 < 0) throw IllegalStateException("eof")
    val b1 = input.read()
    if (b1 < 0) throw IllegalStateException("eof")
    val fin = b0 and 0x80 != 0
    val opcode = b0 and 0x0F
    val masked = b1 and 0x80 != 0
    var length = (b1 and 0x7F).toLong()
    when (length) {
        126L -> length = ((read1(input).toLong() shl 8) or read1(input).toLong())
        127L -> {
            var value = 0L
            for (i in 0 until 8) value = (value shl 8) or read1(input).toLong()
            length = value
        }
    }
    var key = ByteArray(0)
    if (masked) key = readN(input, 4)
    val payload = readN(input, length.toInt())
    if (masked) for (i in payload.indices) payload[i] = (payload[i].toInt() xor key[i and 3].toInt()).toByte()
    return Frame(fin, opcode, payload)
}

private fun maskFrame(opcode: Int, payload: ByteArray): ByteArray {
    val key = byteArrayOf(0x11, 0x22, 0x33, 0x44)
    val out = java.io.ByteArrayOutputStream(payload.size + 14)
    out.write((opcode or 0x80) and 0xFF)
    when {
        payload.size < 126 -> out.write(0x80 or payload.size)
        payload.size <= 0xFFFF -> {
            out.write(0x80 or 126)
            out.write(payload.size shr 8)
            out.write(payload.size)
        }

        else -> {
            out.write(0x80 or 127)
            for (shift in 7 downTo 0) out.write(((payload.size.toLong() shr (8 * shift)) and 0xFF).toInt())
        }
    }
    out.write(key)
    for (i in payload.indices) out.write((payload[i].toInt() xor key[i and 3].toInt()) and 0xFF)
    return out.toByteArray()
}

private fun closeInfo(payload: ByteArray): Pair<Int, String> {
    if (payload.size < 2) return 1005 to ""
    val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
    return code to String(payload, 2, payload.size - 2, StandardCharsets.UTF_8)
}

// ---- 辅助 ----

private fun readLine(input: InputStream): String? {
    val buffer = java.io.ByteArrayOutputStream(64)
    while (true) {
        val c = input.read()
        if (c < 0) return if (buffer.size() == 0) null else String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
        if (c == '\n'.code) {
            val bytes = buffer.toByteArray()
            val end = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
            return String(bytes, 0, end, StandardCharsets.ISO_8859_1)
        }
        buffer.write(c)
    }
}

private fun read1(input: InputStream): Int {
    val c = input.read()
    if (c < 0) throw IllegalStateException("eof")
    return c
}

private fun readN(input: InputStream, length: Int): ByteArray {
    val out = ByteArray(length)
    var got = 0
    while (got < length) {
        val r = input.read(out, got, length - got)
        if (r < 0) throw IllegalStateException("eof")
        got += r
    }
    return out
}

private val TIME_PATTERN = Regex("\"time\":\"[^\"]*\"")
private val CID_PATTERN = Regex("\"clientId\":\"[0-9a-f]{24}\"")

private fun normalize(text: String): String =
    CID_PATTERN.replace(TIME_PATTERN.replace(text, "\"time\":\"TS\""), "\"clientId\":\"CID\"")

private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

private fun unb64Bytes(text: String): ByteArray =
    if (text.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)

private fun unb64(text: String): String = String(unb64Bytes(text), StandardCharsets.UTF_8)

private fun dash(text: String): String = if (text.isEmpty()) "-" else text
