package com.iserwa.canyou.net

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 流式 `multipart/form-data` 解析，成帧判据与 Go 的 `mime/multipart` 一致：
 * 分隔行是 `CRLF + "--" + boundary`，其后跟 `CRLF`（还有下一段）或 `--`（结束段）。
 *
 * 与探针 `tools/probe/java/MultipartStream.java` 的关键差别：探针是「整段读进内存再决定是否落盘」，
 * 那在 2 GB 上传时必然 OOM。这里改成**边扫边界边写出**：首次超过 [maxMemory] 就建临时文件，
 * 已缓冲的部分先刷过去，之后直接顺序落盘（见 STATUS.md K-12）。
 */
class MultipartStream(
    boundary: String,
    private val maxMemory: Long = UPLOAD_MEMORY_BUFFER,
    private val maxTotal: Long = MAX_UPLOAD_BYTES,
    private val tempDir: File,
    private val readChunk: Int = 64 * 1024,
) {

    class ParseException(message: String) : IOException(message)

    /** 一个分片。[content] 为内存内容；转盘后为 null，改从 [tempFile] 取回 */
    class Part internal constructor(
        val name: String,
        val filename: String,
        val contentType: String,
        val size: Long,
        private val content: ByteArray?,
        val tempFile: File?,
    ) {
        val spilled: Boolean get() = tempFile != null

        fun bytes(): ByteArray = content ?: tempFile!!.readBytes()

        /** 上传落盘时用来流式拷贝，避免把大文件再整块读进内存 */
        fun open(): InputStream = if (content != null) content.inputStream() else tempFile!!.inputStream()

        internal fun delete() {
            tempFile?.delete()
        }
    }

    /** "--boundary" */
    private val marker: ByteArray = ("--$boundary").toByteArray(StandardCharsets.ISO_8859_1)

    /** "\r\n--boundary" */
    private val needle: ByteArray = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte()) + marker

    private val tempFiles = ArrayList<File>()
    private var totalBytes = 0L

    fun tempFiles(): List<File> = tempFiles

    /** 对应 Go 的 `request.MultipartForm.RemoveAll()`：临时文件必须一个不剩 */
    fun removeAll() {
        for (file in tempFiles) file.delete()
        tempFiles.clear()
    }

    fun parse(input: InputStream): List<Part> {
        val parts = ArrayList<Part>()
        totalBytes = 0
        try {
            val buf = Buf(input)
            // 1. 跳过 preamble，定位首个分隔行
            val at = buf.indexOf(marker, PREAMBLE_LIMIT)
            if (at < 0) throw ParseException("缺少起始 boundary")
            buf.skip(at + marker.size)
            while (true) {
                val rest = buf.readLine() ?: throw ParseException("boundary 行被截断")
                if (rest.startsWith("--")) break // 结束段
                if (rest.isNotEmpty()) throw ParseException("boundary 行有尾随内容: $rest")
                val headers = buf.readHeaders()
                parts.add(readPart(buf, headers))
            }
            return parts
        } catch (e: Throwable) {
            // Go 在 ParseMultipartForm 失败时同样会清掉已经写出的临时文件
            removeAll()
            throw e
        }
    }

    private fun readPart(buf: Buf, headers: Map<String, String>): Part {
        val sink = PartSink()
        try {
            consumeUntilBoundary(buf, sink)
            val disposition = contentDisposition(headers["content-disposition"] ?: "")
            return sink.finish(disposition.first, disposition.second, headers["content-type"] ?: "")
        } catch (e: Throwable) {
            sink.discard()
            throw e
        }
    }

    /**
     * 把内容写到下一个分隔行为止。分隔符前的 CRLF 属成帧开销，不计入内容；
     * 每写一块都累计总量，超过 [maxTotal] 立刻止损，不等读完整段。
     */
    private fun consumeUntilBoundary(buf: Buf, sink: PartSink) {
        while (true) {
            val at = buf.search(needle, 0)
            if (at >= 0) {
                sink.write(buf.peek(at))
                buf.skip(at + needle.size)
                return
            }
            // 未命中：除可能被切开的尾巴（needle.size-1 字节）外全部写出
            val keep = minOf(needle.size - 1, buf.len())
            val emit = buf.len() - keep
            if (emit > 0) {
                sink.write(buf.peek(emit))
                buf.skip(emit)
            }
            if (!buf.fill()) throw ParseException("缺少结束 boundary")
        }
    }

    /** 内容先落内存，超过阈值就转临时文件；两处都按 [maxTotal] 记账 */
    private inner class PartSink : OutputStream() {

        private val memory = ByteArrayOutputStream()
        private var file: File? = null
        private var output: OutputStream = memory

        var size: Long = 0
            private set

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            if (totalBytes + len > maxTotal) throw ParseException("请求体超过上限")
            if (file == null && memory.size() + len > maxMemory) spill()
            output.write(b, off, len)
            size += len
            totalBytes += len
        }

        private fun spill() {
            tempDir.mkdirs()
            val target = File.createTempFile("mp-", ".part", tempDir)
            val stream = BufferedOutputStream(FileOutputStream(target), 64 * 1024)
            memory.writeTo(stream)
            memory.reset()
            file = target
            output = stream
            tempFiles.add(target)
        }

        fun finish(name: String, filename: String, contentType: String): Part {
            (output as? BufferedOutputStream)?.flush()
            return if (file == null) {
                Part(name, filename, contentType, size, memory.toByteArray(), null)
            } else {
                (output as? BufferedOutputStream)?.close()
                Part(name, filename, contentType, size, null, file)
            }
        }

        fun discard() {
            runCatching { (output as? BufferedOutputStream)?.close() }
            file?.let { tempFiles.remove(it); it.delete() }
            file = null
            memory.reset()
        }
    }

    // ---- Content-Disposition / RFC 5987 ----

    companion object {

        /** 与 `internal/share/upload.go` 一致 */
        const val MAX_UPLOAD_BYTES: Long = 2L shl 30

        /** 与 `internal/share/upload.go` 的 `uploadMemoryBuffer` 一致 */
        const val UPLOAD_MEMORY_BUFFER: Long = 32L shl 20

        /** preamble 正常为 0 字节，这里给个上限免得不讲理的客户端把内存吃干 */
        private const val PREAMBLE_LIMIT = 1L shl 20

        /**
         * 从 `Content-Type` 里取 boundary。Go 用 `mime.ParseMediaType`，缺失即
         * "no multipart boundary param in Content-Type"；这里返回 null 交给调用方写 400。
         */
        fun boundaryOf(contentType: String?): String? {
            if (contentType == null) return null
            val semi = contentType.indexOf(';')
            if (semi < 0) return null
            for (chunk in contentType.substring(semi + 1).split(";")) {
                val eq = chunk.indexOf('=')
                if (eq < 0) continue
                if (chunk.substring(0, eq).trim().lowercase(Locale.ROOT) != "boundary") continue
                val value = unquote(chunk.substring(eq + 1).trim())
                return value.ifEmpty { null }
            }
            return null
        }

        /** 返回 (name, filename)。`filename*` 优先，且需按 RFC 5987 百分号解码 */
        fun contentDisposition(value: String): Pair<String, String> {
            var name = ""
            var filename = ""
            var filenameStar = ""
            val semi = value.indexOf(';')
            if (semi >= 0) {
                for (chunk in value.substring(semi + 1).split(";")) {
                    val eq = chunk.indexOf('=')
                    if (eq < 0) continue
                    val key = chunk.substring(0, eq).trim().lowercase(Locale.ROOT)
                    val raw = unquote(chunk.substring(eq + 1).trim())
                    when (key) {
                        "name" -> name = raw
                        "filename" -> filename = raw
                        "filename*" -> filenameStar = raw
                    }
                }
            }
            if (filenameStar.isNotEmpty()) {
                val decoded = decodeRfc5987(filenameStar)
                if (decoded != null) return name to decoded
            }
            return name to filename
        }

        private fun unquote(v: String): String {
            if (v.length >= 2 && v.first() == '"' && v.last() == '"') {
                return v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            }
            return v
        }

        /** `charset'lang'percent-encoded` */
        fun decodeRfc5987(v: String): String? {
            val first = v.indexOf('\'')
            val second = if (first < 0) -1 else v.indexOf('\'', first + 1)
            if (first < 0 || second < 0) return null
            val charset: Charset = try {
                val label = v.substring(0, first)
                Charset.forName(if (label.isEmpty()) "UTF-8" else label)
            } catch (e: Exception) {
                return null
            }
            val value = v.substring(second + 1)
            val out = ByteArrayOutputStream(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%') {
                    if (i + 2 >= value.length) return null
                    val hi = Character.digit(value[i + 1], 16)
                    val lo = Character.digit(value[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
                out.write(c.code)
                i++
            }
            return String(out.toByteArray(), charset)
        }
    }

    // ---- 带保留区的缓冲读取 ----

    /**
     * 每次只从 socket 读一小块，boundary 因此可能落在任意位置；
     * 未命中时保留 needle.size-1 字节尾巴，跨块的分隔符不会漏判。
     */
    private inner class Buf(private val input: InputStream) {

        private val chunk = ByteArray(readChunk)
        private var bytes = ByteArray(0)
        private var pos = 0
        private var eof = false

        fun len(): Int = bytes.size - pos

        /** 读满一块；返回是否还有数据可读 */
        fun fill(): Boolean {
            if (eof) return false
            val n = input.read(chunk)
            if (n < 0) {
                eof = true
                return false
            }
            val merged = ByteArray(len() + n)
            System.arraycopy(bytes, pos, merged, 0, len())
            System.arraycopy(chunk, 0, merged, len(), n)
            bytes = merged
            pos = 0
            return true
        }

        /** 在已读窗口里找 needle，未命中就继续读，直到命中、超过 [limit] 或 EOF */
        fun indexOf(target: ByteArray, limit: Long): Int {
            while (true) {
                val at = search(target, 0)
                if (at >= 0) return at
                if (eof) return -1
                if (len() > limit) return -1
                fill()
            }
        }

        fun search(target: ByteArray, from: Int): Int {
            val limit = len() - target.size
            var i = from
            while (i <= limit) {
                var j = 0
                while (j < target.size && bytes[pos + i + j] == target[j]) j++
                if (j == target.size) return i
                i++
            }
            return -1
        }

        /** 只读取不消费 */
        fun peek(n: Int): ByteArray {
            if (n == 0) return ByteArray(0)
            val out = ByteArray(n)
            System.arraycopy(bytes, pos, out, 0, n)
            return out
        }

        fun skip(n: Int) {
            pos = minOf(bytes.size, pos + n)
        }

        fun readLine(): String? {
            val line = ByteArrayOutputStream()
            while (true) {
                if (len() == 0 && !fill()) {
                    return if (line.size() == 0) null else String(line.toByteArray(), StandardCharsets.UTF_8)
                }
                var nl = -1
                for (i in 0 until len()) {
                    if (bytes[pos + i] == '\n'.code.toByte()) {
                        nl = i
                        break
                    }
                }
                if (nl < 0) {
                    val all = peek(len())
                    line.write(all, 0, all.size)
                    skip(len())
                    continue
                }
                val upTo = peek(nl)
                line.write(upTo, 0, upTo.size)
                skip(nl + 1)
                val s = String(line.toByteArray(), StandardCharsets.UTF_8)
                return if (s.endsWith("\r")) s.substring(0, s.length - 1) else s
            }
        }

        fun readHeaders(): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine() ?: throw ParseException("分片头部被截断")
                if (line.isEmpty()) return headers
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }
        }
    }
}
