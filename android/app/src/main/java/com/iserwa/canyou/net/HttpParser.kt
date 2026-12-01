package com.iserwa.canyou.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 请求行与头部的解析，是 `net/http` 服务端用量的最小子集。
 *
 * 逐条对应 `tools/probe/java/HttpLite.java`，那份实现已通过 A0-2 的 54 条报文逐字节比对；
 * 这里只做语言转写，判定顺序一律不改，否则会出现「探针通过、线上不一致」的最坏情况。
 */
internal object HttpParser {

    /** 请求行 + 全部头部的总字节上限，防内存放大 */
    const val MAX_HEADER_BYTES = 64 * 1024

    /** 头部条数上限 */
    const val MAX_HEADER_LINES = 100

    /** 读到 null 表示连接在两次请求之间被对端正常关闭 */
    fun readRequest(input: InputStream): HttpRequest? {
        val line = readLine(input) ?: return null
        if (line.isEmpty()) return null // 连接空闲关闭

        val parts = line.split(" ", limit = 3)
        if (parts.size < 3 || parts[2].indexOf('/') < 0) {
            throw ProtocolException("bad request line: $line")
        }
        // 版本串整段保留为 "HTTP/1.1"，与 net/http 的 Request.Proto 一致
        val version = parts[2]
        if (version != "HTTP/1.1" && version != "HTTP/1.0") {
            throw ProtocolException("bad http version: $version")
        }

        val headers = LinkedHashMap<String, MutableList<String>>()
        var bytes = line.length + 2
        var lines = 0
        while (true) {
            val h = readLine(input) ?: throw EOFException("closed during headers")
            bytes += h.length + 2
            lines++
            if (bytes > MAX_HEADER_BYTES || lines > MAX_HEADER_LINES) {
                throw ProtocolException("header too large")
            }
            if (h.isEmpty()) break
            val colon = h.indexOf(':')
            if (colon <= 0) throw ProtocolException("bad header line: $h")
            val name = h.substring(0, colon)
            if (!isToken(name)) {
                // net/http 的 readRequest：头部名不是 token 直接 400 "invalid header name"
                throw ProtocolException("invalid header name").apply { reason = "invalid header name" }
            }
            val value = trimSpace(h.substring(colon + 1))
            headers.getOrPut(name.lowercase(Locale.ROOT)) { ArrayList() }.add(value)
        }

        val request = HttpRequest(parts[0], parts[1], version, headers)
        request.keepAlive = if (version == "HTTP/1.1") {
            !hasToken(headers["connection"], "close")
        } else {
            hasToken(headers["connection"], "keep-alive")
        }

        var te = headers["transfer-encoding"]?.joinToString(",") ?: ""
        if (te.isNotEmpty()) {
            for (token in te.split(",")) {
                val t = trimSpace(token).lowercase(Locale.ROOT)
                if (t != "chunked") throw ProtocolException("unsupported transfer-encoding: $t")
            }
            te = "chunked"
        }
        request.transferEncoding = te

        val cl = headers["content-length"]?.firstOrNull()
        if (cl != null) {
            request.contentLength = trimSpace(cl).toLongOrNull()
                ?: throw ProtocolException("bad content-length: $cl")
            if (request.contentLength < 0) throw ProtocolException("negative content-length")
        }
        request.body = when {
            te == "chunked" -> ChunkedStream(input)
            request.contentLength >= 0 -> LimitedStream(input, request.contentLength)
            else -> {
                request.contentLength = -1
                LimitedStream(input, 0)
            }
        }
        return request
    }

    /**
     * 读到 CR、LF 或流结束。允许裸 LF（宽松），但 CRLF 是标准；
     * 用 ISO-8859-1 逐字节映射，保证头部字节不被改写。
     */
    fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var seen = 0
        while (true) {
            val c = input.read()
            if (c < 0) break
            seen++
            if (seen > MAX_HEADER_BYTES) throw ProtocolException("line too long")
            if (c == '\n'.code) return buf.toString(StandardCharsets.ISO_8859_1.name())
            if (c == '\r'.code) {
                input.mark(1)
                if (input.read() != '\n'.code) input.reset()
                return buf.toString(StandardCharsets.ISO_8859_1.name())
            }
            buf.write(c)
        }
        return if (seen == 0) null else buf.toString(StandardCharsets.ISO_8859_1.name())
    }

    fun hasToken(values: List<String>?, token: String): Boolean {
        if (values == null) return false
        for (v in values) {
            for (part in v.split(",")) {
                if (trimSpace(part).equals(token, ignoreCase = true)) return true
            }
        }
        return false
    }

    /** RFC 7230 token，与 Go 的 `httpguts.ValidHeaderFieldName` 同判据 */
    fun isToken(s: String): Boolean {
        if (s.isEmpty()) return false
        for (c in s) {
            if (c.code <= 0x20 || c.code >= 0x7F || ")(<@,;:\\\"/[]?={}".indexOf(c) >= 0) {
                return false
            }
        }
        return true
    }

    fun trimSpace(s: String): String {
        var i = 0
        var j = s.length
        while (i < j && (s[i] == ' ' || s[i] == '\t')) i++
        while (j > i && (s[j - 1] == ' ' || s[j - 1] == '\t')) j--
        return s.substring(i, j)
    }
}
