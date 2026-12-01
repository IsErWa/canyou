package com.iserwa.canyou.share

import com.iserwa.canyou.api.Transfer
import com.iserwa.canyou.bandwidth.RateLimiter
import com.iserwa.canyou.net.HttpProto
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom

/**
 * `http.FileServer(http.Dir(root))` 的等价实现：目录列表、单文件下载、预览与 Range。
 *
 * 判定顺序严格照 `net/http/fs.go` 的 `serveFile`（也是 A0-2 探针验证过的顺序）：
 * `index.html` 重定向 → 目录补斜杠 → 非目录带斜杠回上级 → 目录 index.html → 目录列表 → serveContent。
 *
 * 与探针 `ProbeServer.serveFile` 的唯一差别是**不把整份文件读进内存**：
 * 探针为了逐字节 diff 才 `readAllBytes`，这里按 32 KiB 分块流式下发，并顺路取限速令牌。
 */
class FileServer(private val root: File) {

    fun serve(
        request: HttpRequest,
        response: HttpResponse,
        limiter: RateLimiter? = null,
        transfer: Transfer? = null,
    ) {
        servePath(request, response, request.decodedPath(), limiter, transfer)
    }

    fun servePath(
        request: HttpRequest,
        response: HttpResponse,
        urlPath: String,
        limiter: RateLimiter?,
        transfer: Transfer? = null,
    ) {
        if (urlPath.endsWith("/index.html")) {
            localRedirect(request, response, "./")
            return
        }
        val name = PathUtil.clean("/$urlPath")
        val file = if (name == "/") root else File(root, name.substring(1))
        if (!insideRoot(file) || !file.exists()) {
            notFound(response)
            return
        }
        var isDirectory = file.isDirectory
        if (isDirectory && !urlPath.endsWith("/")) {
            localRedirect(request, response, PathUtil.base(urlPath) + "/")
            return
        }
        if (!isDirectory && urlPath.endsWith("/")) {
            val base = PathUtil.base(urlPath)
            if (base == "/" || base == ".") {
                error(response, "http: attempting to traverse a non-directory", 500, 0, transfer)
                return
            }
            localRedirect(request, response, "../$base")
            return
        }
        var target = file
        if (isDirectory) {
            val index = File(file, "index.html")
            if (index.isFile) {
                target = index
                isDirectory = false
            }
        }
        if (isDirectory) {
            serveDirectory(request, response, target, transfer)
            return
        }
        serveContent(request, response, target, name, limiter, transfer)
    }

    // ---- serveContent ----

    private fun serveContent(
        request: HttpRequest,
        response: HttpResponse,
        file: File,
        name: String,
        limiter: RateLimiter?,
        transfer: Transfer?,
    ) {
        val size = file.length()
        val modtime = file.lastModified()

        response.header("Last-Modified", HttpProto.httpDate(modtime))
        // FileServer 从不生成 ETag，因此带具体值的 If-Match / If-None-Match 都永远不命中
        val etag = response.header("etag")

        var match = HttpProto.checkIfMatch(request.header("if-match"), etag)
        if (match == HttpProto.COND_NONE) {
            match = HttpProto.checkIfUnmodifiedSince(request.header("if-unmodified-since"), modtime)
        }
        if (match == HttpProto.COND_FALSE) {
            response.status = 412
            response.writeNoBody(0)
            return
        }

        val none = HttpProto.checkIfNoneMatch(request.header("if-none-match"), etag)
        if (none == HttpProto.COND_FALSE) {
            if (request.method == "GET" || request.method == "HEAD") {
                notModified(response, modtime)
            } else {
                response.status = 412
                response.writeNoBody(0)
            }
            return
        }
        if (none == HttpProto.COND_NONE &&
            HttpProto.checkIfModifiedSince(request.header("if-modified-since"), modtime) == HttpProto.COND_FALSE
        ) {
            notModified(response, modtime)
            return
        }

        var rangeHeader = request.header("range")
        if (!rangeHeader.isNullOrEmpty() &&
            HttpProto.checkIfRange(request.header("if-range"), etag, modtime) == HttpProto.COND_FALSE
        ) {
            rangeHeader = null // If-Range 不成立则整份下发
        }

        var contentType = HttpProto.typeByExtension(name)
        if (contentType.isEmpty()) {
            contentType = HttpProto.detectContentType(readHead(file, 512))
        }
        response.header("Content-Type", contentType)

        var code = 200
        var ranges: List<HttpProto.HttpRange> = emptyList()
        if (rangeHeader != null) {
            val parsed = HttpProto.parseRange(rangeHeader, size)
            if (parsed.malformed) {
                error(response, "invalid range", 416, modtime, transfer)
                return
            }
            if (parsed.noOverlap) {
                if (size != 0L) {
                    response.header("Content-Range", "bytes */$size")
                    error(response, "invalid range: failed to overlap", 416, modtime, transfer)
                    return
                }
            } else {
                ranges = parsed.ranges
                if (HttpProto.sumRangesSize(ranges) > size) {
                    ranges = emptyList() // 疑似攻击或笨客户端，忽略 Range
                }
                if (ranges.isNotEmpty()) code = 206
            }
        }

        if (ranges.size > 1) {
            val boundary = randomBoundary()
            response.header("Content-Type", "multipart/byteranges; boundary=$boundary")
            val length = multipartLength(ranges, contentType, size, boundary)
            response.header("Accept-Ranges", "bytes")
            response.status = code
            response.header("Content-Length", length.toString())
            if (request.method == "HEAD") {
                response.writeNoBody(length)
                return
            }
            writeMultipart(body(response, transfer), ranges, file, contentType, size, boundary, limiter)
            return
        }

        val start: Long
        val length: Long
        if (ranges.size == 1) {
            start = ranges[0].start
            length = ranges[0].length
            response.header("Content-Range", ranges[0].contentRange(size))
        } else {
            start = 0
            length = size
        }
        response.header("Accept-Ranges", "bytes")
        response.status = code
        response.header("Content-Length", length.toString())
        if (request.method == "HEAD") {
            response.writeNoBody(length)
            return
        }
        copyRange(file, start, length, body(response, transfer), limiter)
    }

    // ---- 目录 ----

    private fun serveDirectory(
        request: HttpRequest,
        response: HttpResponse,
        dir: File,
        transfer: Transfer?,
    ) {
        val dirMod = dir.lastModified()
        if (HttpProto.checkIfModifiedSince(request.header("if-modified-since"), dirMod) == HttpProto.COND_FALSE) {
            notModified(response, dirMod)
            return
        }
        val body = directoryListing(dir)
        response.status = 200
        response.header("Content-Type", "text/html; charset=utf-8")
        response.header("Last-Modified", HttpProto.httpDate(dirMod))
        response.header("Content-Length", body.size.toString())
        if (request.method == "HEAD") {
            response.writeNoBody(body.size.toLong())
        } else {
            body(response, transfer).write(body)
        }
    }

    /** Go 1.26 的 `dirList`：无表格只列名字，名称按字节序排序，目录加斜杠 */
    private fun directoryListing(dir: File): ByteArray {
        val names = (dir.list() ?: emptyArray()).sortedArray()
        val sb = StringBuilder(256)
        sb.append("<!doctype html>\n")
        sb.append("<meta name=\"viewport\" content=\"width=device-width\">\n")
        sb.append("<pre>\n")
        for (name in names) {
            val href = name + if (File(dir, name).isDirectory) "/" else ""
            sb.append("<a href=\"").append(href).append("\">").append(htmlText(name)).append("</a>\n")
        }
        sb.append("</pre>\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** Go 的 `htmlReplacer`：只转义 `& < > ' "` 与除空格制表换行外的控制字符 */
    private fun htmlText(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&#34;")
                '\'' -> sb.append("&#39;")
                else -> if (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                    sb.append("&#xfffd;")
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    // ---- 重定向与错误 ----

    /** Go 的 `serveFile` 目录分支：localRedirect 只给 Location + 301，没实体也没 Content-Type */
    private fun localRedirect(request: HttpRequest, response: HttpResponse, target: String) {
        val location = if (request.rawQuery().isEmpty()) target else "$target?${request.rawQuery()}"
        response.status = 301
        response.header("Location", location)
        response.header("Content-Type", null)
        response.writeNoBody(0)
    }

    private fun notModified(response: HttpResponse, modtime: Long) {
        response.status = 304
        response.header("Content-Type", null)
        response.header("Content-Length", null)
        response.header("Last-Modified", HttpProto.httpDate(modtime))
        response.writeNoBody(0)
    }

    private fun notFound(response: HttpResponse) {
        error(response, "404 page not found", 404, 0)
    }

    /**
     * `serveError` + `http.Error`：清掉 Cache-Control/Content-Encoding/Etag，
     * 再给 text/plain; charset=utf-8 与 nosniff，实体以换行结尾并带 Content-Length。
     * 探针实测：416 响应仍保留 Last-Modified。
     */
    private fun error(
        response: HttpResponse,
        text: String,
        code: Int,
        modtime: Long,
        transfer: Transfer? = null,
    ) {
        response.status = code
        response.header("Cache-Control", null)
        response.header("Content-Encoding", null)
        response.header("Etag", null)
        response.header("Content-Type", "text/plain; charset=utf-8")
        response.header("X-Content-Type-Options", "nosniff")
        if (modtime != 0L) response.header("Last-Modified", HttpProto.httpDate(modtime))
        val body = PathUtil.errorBody(text)
        response.header("Content-Length", body.size.toString())
        if (code == 304 || code < 200) {
            response.writeNoBody(0)
        } else {
            body(response, transfer).write(body)
        }
    }

    /**
     * 记账句柄：只在真正写实体的那一刻包一层，绝不提前取 [HttpResponse.body]
     * （那会立刻提交响应头，301/304 的 Location 与 Last-Modified 就丢了）。
     */
    private fun body(response: HttpResponse, transfer: Transfer?): OutputStream =
        transfer?.wrap(response.body()) ?: response.body()

    // ---- 多区间（multipart/byteranges） ----

    private fun partHeaders(range: HttpProto.HttpRange, contentType: String, size: Long, boundary: String, first: Boolean): String {
        // multipart.Writer：首段前面没有 CRLF，后续段以 CRLF 起头；分片头按 key 排序
        return (if (first) "" else "\r\n") + "--" + boundary + "\r\n" +
            "Content-Range: " + range.contentRange(size) + "\r\n" +
            "Content-Type: " + contentType + "\r\n\r\n"
    }

    private fun multipartLength(ranges: List<HttpProto.HttpRange>, contentType: String, size: Long, boundary: String): Long {
        var total = 0L
        ranges.forEachIndexed { index, range ->
            total += partHeaders(range, contentType, size, boundary, index == 0).toByteArray(Charsets.ISO_8859_1).size
            total += range.length
        }
        total += "\r\n--$boundary--\r\n".toByteArray(Charsets.ISO_8859_1).size
        return total
    }

    private fun writeMultipart(
        sink: OutputStream,
        ranges: List<HttpProto.HttpRange>,
        file: File,
        contentType: String,
        size: Long,
        boundary: String,
        limiter: RateLimiter?,
    ) {
        ranges.forEachIndexed { index, range ->
            sink.write(partHeaders(range, contentType, size, boundary, index == 0).toByteArray(Charsets.ISO_8859_1))
            copyRange(file, range.start, range.length, sink, limiter)
        }
        sink.write("\r\n--$boundary--\r\n".toByteArray(Charsets.ISO_8859_1))
    }

    /** Go 的 `randomBoundary`：30 个随机字节按 `%x` 格式化 = 60 个小写十六进制字符（K-14） */
    private fun randomBoundary(): String {
        val bytes = ByteArray(30)
        random.nextBytes(bytes)
        val sb = StringBuilder(60)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    // ---- 读写 ----

    private fun readHead(file: File, n: Int): ByteArray {
        FileInputStream(file).use { input ->
            val buf = ByteArray(n)
            var read = 0
            while (read < n) {
                val got = input.read(buf, read, n - read)
                if (got < 0) break
                read += got
            }
            return buf.copyOf(read)
        }
    }

    /** 从 [start] 起顺序写 [length] 字节；每块先取限速令牌，避免先读后等 */
    private fun copyRange(file: File, start: Long, length: Long, sink: OutputStream, limiter: RateLimiter?) {
        if (length <= 0) return
        FileInputStream(file).use { input ->
            var skipped = 0L
            while (skipped < start) {
                val n = input.skip(start - skipped)
                if (n <= 0) throw IOException("unexpected EOF at $skipped")
                skipped += n
            }
            val buf = ByteArray(COPY_BUFFER)
            var left = length
            while (left > 0) {
                val want = minOf(left, buf.size.toLong()).toInt()
                val n = input.read(buf, 0, want)
                if (n < 0) throw IOException("unexpected EOF, $left bytes left")
                limiter?.acquire(n)
                sink.write(buf, 0, n)
                left -= n
            }
        }
    }

    /** 防路径穿越：清理后的相对路径不会含 `..`，这里再做一次兜底 */
    private fun insideRoot(file: File): Boolean {
        val rootPath = root.absoluteFile.normalize().path
        val targetPath = file.absoluteFile.normalize().path
        return targetPath == rootPath || targetPath.startsWith(rootPath.trimEnd(File.separatorChar) + File.separator)
    }

    private companion object {
        const val COPY_BUFFER = 32 * 1024
        val HEX = "0123456789abcdef".toCharArray()
        val random = SecureRandom()
    }
}
