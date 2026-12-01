package com.iserwa.canyou.ws

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * 服务端 RFC6455 会话，语义逐条照 gorilla v1.5.3，形状来自 A0-3 已与 gorilla 双向验证过的
 * `tools/probe/java/WsLite.java`。
 *
 * 不能图省事的地方（差异会让安卓与 PC 对同一个浏览器表现出不同行为）：
 *   - 帧头问题收集成一条以「, 」连接的说明，用 1002 关闭，检查顺序为
 *     RSV1/2/3 → 帧类型相关（控制帧的 FIN/长度、data before FIN、continuation after FIN、
 *     未知 opcode）→ bad MASK；
 *   - 不强制「长度使用最短编码」：gorilla 没有这项检查，16/64 位扩展编码一律接受；
 *   - 读上限按整条消息累计，超限先发 1009（reason 空）再报错，且不把载荷读进内存；
 *   - 收到 close 一律回声同码、reason 置空的 close（1005 也照回）；
 *   - 协议层不校验文本帧的 UTF-8（`chat.go` 在业务层校验）；
 *   - 控制帧就地处理，不出现在读消息的结果里。
 *
 * 写：gorilla 允许 `WriteControl` 与其他写并发，这里用一把锁串行化所有帧写出。
 */
internal class WsConn(
    private val input: InputStream,
    private val output: OutputStream,
    private val serverSide: Boolean = true,
) : AutoCloseable {

    /** 0 表示不限；`chat.go` 设成 16 KiB */
    var readLimit: Long = 0

    /** gorilla 的 `SetPongHandler`：`chat.go` 只拿它续读超时，不产生事件 */
    var onPong: (() -> Unit)? = null

    private val writeLock = Any()

    /** 已发出关闭帧：gorilla 的 `writeFatal(ErrCloseSent)` 之后所有写入都会失败 */
    @Volatile
    private var closeSent = false

    // gorilla 的读状态
    private var readFinal = true
    private var readRemaining = 0L
    private var readLength = 0L

    /** 一条完整的数据消息 */
    class Message(val opcode: Int, val payload: ByteArray)

    /** 对端发来的关闭帧；code/reason 取值规则同 gorilla 的 `CloseError` */
    class CloseSignal(val code: Int, val reason: String) : IOException("websocket: close $code $reason")

    /**
     * 读到下一条数据消息。控制帧按 gorilla 的默认处理器就地处理：ping → 回 pong；
     * pong → 回调 [onPong]；close → 回声后抛 [CloseSignal]；协议错误 → 1002 后抛 IOException。
     */
    fun readMessage(): Message {
        var baseOpcode = -1
        val buffer = java.io.ByteArrayOutputStream()
        while (true) {
            val frame = advanceFrame() ?: continue
            if (frame.opcode == WsProtocol.OP_CONTINUATION) {
                if (baseOpcode < 0) throw IOException("websocket: continuation after FIN")
            } else {
                baseOpcode = frame.opcode
            }
            buffer.write(frame.payload)
            if (frame.fin) return Message(baseOpcode, buffer.toByteArray())
        }
    }

    private class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    /** 对应 gorilla 的 `advanceFrame`：数据帧返回，控制帧处理后返回 null */
    private fun advanceFrame(): Frame? {
        if (readRemaining > 0) skip(readRemaining)
        // gorilla 在一条消息结束（readFinal）后把累计长度清零
        if (readFinal) readLength = 0

        val b0 = read1()
        if (b0 < 0) throw EOFException("连接已断开，未见帧头")
        val b1 = read1()
        if (b1 < 0) throw EOFException("帧头不完整")
        val fin = (b0 and 0x80) != 0
        val rsv1 = (b0 and 0x40) != 0
        val rsv2 = (b0 and 0x20) != 0
        val rsv3 = (b0 and 0x10) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        val shortLen = (b1 and 0x7F).toLong()

        // 本项目不接受任何扩展，也没有 permessage-deflate：RSV 位非零即协议错误
        val errors = ArrayList<String>(4)
        if (rsv1) errors.add("RSV1 set")
        if (rsv2) errors.add("RSV2 set")
        if (rsv3) errors.add("RSV3 set")
        when (opcode) {
            WsProtocol.OP_CLOSE, WsProtocol.OP_PING, WsProtocol.OP_PONG -> {
                if (shortLen > WsProtocol.MAX_CONTROL_PAYLOAD) errors.add("len > 125 for control")
                if (!fin) errors.add("FIN not set on control")
            }

            WsProtocol.OP_TEXT, WsProtocol.OP_BINARY -> {
                if (!readFinal) errors.add("data before FIN")
                readFinal = fin
            }

            WsProtocol.OP_CONTINUATION -> {
                if (readFinal) errors.add("continuation after FIN")
                readFinal = fin
            }

            else -> errors.add("bad opcode $opcode")
        }
        if (masked != serverSide) errors.add("bad MASK")
        if (errors.isNotEmpty()) throw protocolError(errors.joinToString(", "))

        var len = shortLen
        if (shortLen == 126L) {
            val hi = read1()
            val lo = read1()
            if (hi < 0 || lo < 0) throw EOFException("扩展长度被截断")
            len = ((hi.toLong() and 0xFF) shl 8) or (lo.toLong() and 0xFF)
        } else if (shortLen == 127L) {
            var v = 0L
            for (i in 0 until 8) {
                val c = read1()
                if (c < 0) throw EOFException("64 位长度被截断")
                v = (v shl 8) or (c.toLong() and 0xFF)
            }
            len = v
        }
        // gorilla 的 setReadRemaining：最高位为 1（负数）直接按读上限错误处理，不发关闭帧
        if (len < 0) throw IOException("websocket: read limit exceeded")
        readRemaining = len

        var key: ByteArray? = null
        if (masked) {
            key = ByteArray(4)
            readFully(key)
        }

        val isData = opcode == WsProtocol.OP_CONTINUATION || opcode == WsProtocol.OP_TEXT || opcode == WsProtocol.OP_BINARY
        if (isData) {
            readLength += readRemaining
            if (readLength < 0) throw IOException("websocket: read limit exceeded")
            if (readLimit > 0 && readLength > readLimit) {
                // 先按 1009 通知，再报错；载荷一个字节都不读进内存
                writeClose(WsProtocol.CLOSE_TOO_BIG, "")
                throw IOException("websocket: read limit exceeded")
            }
        }
        readRemaining = 0
        val payload = ByteArray(len.toInt())
        readFully(payload)
        if (key != null) maskBytes(key, payload)

        if (isData) return Frame(fin, opcode, payload)
        when (opcode) {
            WsProtocol.OP_PING -> writeFrame(WsProtocol.OP_PONG, payload, true)
            WsProtocol.OP_PONG -> onPong?.invoke()
            WsProtocol.OP_CLOSE -> handleClose(payload)
            else -> throw protocolError("bad opcode $opcode")
        }
        return null
    }

    private fun handleClose(payload: ByteArray) {
        var code = WsProtocol.CLOSE_NO_STATUS
        var text = ""
        if (payload.size >= 2) {
            code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
            if (!WsProtocol.isValidReceivedCloseCode(code)) throw protocolError("bad close code $code")
            if (!WsProtocol.isValidUtf8(payload, 2, payload.size - 2)) {
                throw protocolError("invalid utf8 payload in close frame")
            }
            text = String(payload, 2, payload.size - 2, StandardCharsets.UTF_8)
        }
        // gorilla 默认 close handler：回声同码、reason 置空
        writeClose(code, "")
        throw CloseSignal(code, text)
    }

    /** 对应 gorilla 的 `handleProtocolError`：1002 + 截断到 125 字节的说明文本 */
    private fun protocolError(message: String): IOException {
        var data = WsProtocol.formatClose(WsProtocol.CLOSE_PROTOCOL, message)
        if (data.size > WsProtocol.MAX_CONTROL_PAYLOAD) data = data.copyOf(WsProtocol.MAX_CONTROL_PAYLOAD)
        writeFrame(WsProtocol.OP_CLOSE, data, true)
        return IOException("websocket: $message")
    }

    // ---- 发送 ----

    fun writeText(text: String) {
        writeFrame(WsProtocol.OP_TEXT, text.toByteArray(StandardCharsets.UTF_8), true)
    }

    fun writePing(payload: ByteArray = ByteArray(0)) {
        writeFrame(WsProtocol.OP_PING, payload, true)
    }

    fun writeClose(code: Int, reason: String?) {
        writeFrame(WsProtocol.OP_CLOSE, WsProtocol.formatClose(code, reason), true)
    }

    private fun writeFrame(opcode: Int, payload: ByteArray, fin: Boolean) {
        val frame = java.io.ByteArrayOutputStream(payload.size + 14)
        frame.write((if (fin) 0x80 else 0x00) or opcode)
        // 客户端方向必须掩码，服务端方向绝不掩码（与 gorilla 的 client 标志一致）
        val maskBit = if (serverSide) 0 else 0x80
        when {
            payload.size < 126 -> frame.write(maskBit or payload.size)
            payload.size <= 0xFFFF -> {
                frame.write(maskBit or 126)
                frame.write(payload.size shr 8)
                frame.write(payload.size)
            }

            else -> {
                frame.write(maskBit or 127)
                for (shift in 7 downTo 0) frame.write(((payload.size.toLong() shr (8 * shift)) and 0xFF).toInt())
            }
        }
        if (serverSide) {
            frame.write(payload)
        } else {
            val key = ByteArray(4)
            java.security.SecureRandom().nextBytes(key)
            frame.write(key)
            for (i in payload.indices) frame.write((payload[i].toInt() xor key[i and 3].toInt()) and 0xFF)
        }
        val bytes = frame.toByteArray()
        synchronized(writeLock) {
            // gorilla 的 `writeFatal(ErrCloseSent)`：关闭帧只发一次，之后任何写入都直接失败。
            // 少了这一条，协议错误（1002）后 readPump 的收尾会再补一帧 1000，对端能看到两帧。
            if (closeSent) throw IOException("websocket: close sent")
            output.write(bytes)
            output.flush()
            if (opcode == WsProtocol.OP_CLOSE) closeSent = true
        }
    }

    override fun close() {
        try {
            output.flush()
        } catch (e: IOException) {
            // 已经断开
        }
    }

    // ---- 读辅助 ----

    private fun skip(n: Long) {
        var left = n
        val sink = ByteArray(8192)
        while (left > 0) {
            val r = input.read(sink, 0, minOf(sink.size.toLong(), left).toInt())
            if (r < 0) throw EOFException("跳过残留载荷时连接断开")
            left -= r
        }
    }

    private fun read1(): Int = input.read()

    private fun readFully(buffer: ByteArray) {
        var got = 0
        while (got < buffer.size) {
            val r = input.read(buffer, got, buffer.size - got)
            if (r < 0) throw EOFException("载荷被截断，已读 $got/${buffer.size}")
            got += r
        }
    }

    private fun maskBytes(key: ByteArray, payload: ByteArray) {
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor key[i and 3].toInt()).toByte()
    }
}
