package com.iserwa.canyou.net

import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * 请求体解码与响应成帧。逐条对应 `tools/probe/java/HttpLite.java` 的成帧部分，
 * 那份实现已经过 A0-2 的 54 条报文逐字节比对（STATUS.md K-15/K-16/K-19）。
 */

/** 报文不合法：非 null 的 [reason] 会拼进状态行，对应 Go 的 `badRequestError` */
internal class ProtocolException(message: String) : IOException(message) {
    var reason: String? = null
}

/** 响应体的三种成帧方式：分块、按声明长度直写、无实体 */
internal abstract class Framing {

    abstract fun stream(): OutputStream

    /** 声明了 Content-Length 时必须对账，写多写少都断连，不留半截响应给客户端猜 */
    open fun limit(n: Long): OutputStream = Counting(::stream, n)

    open fun end() {}

    companion object {
        fun chunked(out: OutputStream): Framing = object : Framing() {
            override fun stream(): OutputStream = object : OutputStream() {
                override fun write(b: Int) {
                    write(byteArrayOf(b.toByte()), 0, 1)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (len == 0) return
                    out.write(Integer.toHexString(len).toByteArray(StandardCharsets.US_ASCII))
                    out.write('\r'.code)
                    out.write('\n'.code)
                    out.write(b, off, len)
                    out.write('\r'.code)
                    out.write('\n'.code)
                }

                override fun flush() {
                    out.flush()
                }
            }

            override fun end() {
                out.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            }
        }

        fun passthrough(out: OutputStream): Framing = object : Framing() {
            override fun stream(): OutputStream = out
        }

        fun none(): Framing = object : Framing() {
            override fun stream(): OutputStream = object : OutputStream() {
                override fun write(b: Int) {
                    // 无实体响应，静默丢弃
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                }
            }
        }
    }
}

/** 声明长度与实际写入严格对账，不一致就抛 IOException 让连接断开 */
internal class Counting(private val delegate: () -> OutputStream, private val limit: Long) :
    FilterOutputStream(delegate()) {

    private var left = limit

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > left) throw IOException("body exceeds declared Content-Length $limit")
        out.write(b, off, len)
        left -= len.toLong()
    }

    override fun write(b: Int) {
        if (left <= 0) throw IOException("body exceeds declared Content-Length $limit")
        out.write(b)
        left--
    }

    override fun close() {
        if (left != 0L) throw IOException("body short of declared Content-Length by $left")
        super.close()
    }
}

/** 按 Content-Length 截断的读取器 */
internal class LimitedStream(private val input: InputStream, private var left: Long) : InputStream() {

    override fun read(): Int {
        if (left <= 0) return -1
        val b = input.read()
        if (b < 0) throw EOFException("body shorter than Content-Length")
        left--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw EOFException("body shorter than Content-Length")
        left -= n.toLong()
        return n
    }

    fun drain() {
        val sink = ByteArray(8192)
        while (read(sink, 0, sink.size) > 0) {
            // 排空即可
        }
    }
}

/** chunked 请求体解码器：跨 buffer 的 chunk 头与扩展行都要能接住 */
internal class ChunkedStream(private val input: InputStream) : InputStream() {

    private var remaining = 0L
    private var eof = false

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (eof) return -1
        if (remaining == 0L) {
            val line = HttpParser.readLine(input) ?: throw EOFException("chunk header truncated")
            val semi = line.indexOf(';')
            val sizeToken = HttpParser.trimSpace(if (semi < 0) line else line.substring(0, semi))
            if (sizeToken.isEmpty()) throw ProtocolException("empty chunk size line")
            val size = sizeToken.toLongOrNull(16) ?: throw ProtocolException("bad chunk size: $sizeToken")
            if (size == 0L) {
                // 终止块之后可能有 trailer 头，逐行读到空行为止
                var trailer = HttpParser.readLine(input)
                while (trailer != null && trailer.isNotEmpty()) {
                    trailer = HttpParser.readLine(input) // trailer 暂不使用，只要求能读干净
                }
                if (trailer == null) throw EOFException("chunked body not terminated")
                eof = true
                return -1
            }
            remaining = size
        }
        val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n < 0) throw EOFException("chunk data truncated")
        remaining -= n.toLong()
        if (remaining == 0L) {
            HttpParser.readLine(input) ?: throw EOFException("missing CRLF after chunk")
        }
        return n
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    fun drain() {
        val sink = ByteArray(8192)
        while (read(sink, 0, sink.size) > 0) {
            // 排空即可
        }
    }
}
