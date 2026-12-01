package com.iserwa.canyou.api

import com.iserwa.canyou.bandwidth.BandwidthManager
import com.iserwa.canyou.bandwidth.Direction
import com.iserwa.canyou.bandwidth.RateLimiter
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.MultipartStream
import com.iserwa.canyou.share.PathUtil
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * `POST /upload`：接收 multipart 上传并就地返回 JSON，照 `internal/share/upload.go` 逐条对齐。
 *
 * 判定顺序（照 Go，不能调换，否则错误码会漂）：
 * 405 非 POST → 400 未配置上传目录 → 413 声明长度超 2 GB → 500 上传目录不可用 →
 * 413 解析失败/超限 → 400 没有名为 `file` 的分片 → 200 带 `saved`/`failed`。
 *
 * 三个必须守住的口径：
 * - **改名递增**：重名按 `主名(N)扩展名` 找第一个空位，扩展名判定照 `filepath.Ext`
 *   （`.bashrc` 的扩展名是它全名，`a.tar.gz` 的扩展名是 `.gz`）；
 * - **只取基名**：`../../x.txt`、`C:\dir\y.txt` 都落成基名，与 PC 版一致（基名按 `\` 与 `/`
 *   双分隔符切，见 [PathUtil.fileBase]）；
 * - **无残留**：解析失败要把已写的临时文件清干净，`MultipartStream.removeAll()` 就是
 *   Go 的 `MultipartForm.RemoveAll()`。
 *
 * 错误文案里的 `（%v）` 在两端不可能逐字相同（Go 的 `os` 错误 vs JVM 的异常消息），
 * 这里只保证「基名 + 失败计数」可对齐，正文按平台（STATUS.md K-18/K-34）。
 */
class UploadApi(
    /** 落盘目录；null 或空路径表示「服务端未配置上传目录」（PC 版 `uploadDir == ""`） */
    private val uploadDir: File?,
    /** multipart 解析超过内存阈值后的临时文件目录 */
    private val tempDir: File,
    /** 限速与按 IP 分桶；null 表示不限速（探针与单元测试用） */
    private val bandwidth: BandwidthManager? = null,
    /** 整个请求体的字节上限，对应 `maxUploadBytes`（2 GB）；探针用更小的值模拟溢出（K-12） */
    private val maxBytes: Long = MultipartStream.MAX_UPLOAD_BYTES,
    /** 分片内容在内存里保留的字节数，对应 `uploadMemoryBuffer`（32 MiB） */
    private val maxMemory: Long = MultipartStream.UPLOAD_MEMORY_BUFFER,
) {

    fun serve(request: HttpRequest, response: HttpResponse) {
        if (request.method != "POST") {
            reply(response, 405, UploadResult(message = "上传仅支持 POST"))
            return
        }
        val dir = uploadDir
        if (dir == null || dir.path.isEmpty()) {
            reply(response, 400, UploadResult(message = "服务端未配置上传目录"))
            return
        }
        if (request.contentLength > maxBytes) {
            reply(response, 413, UploadResult(message = "上传解析失败或文件过大"))
            return
        }
        // os.MkdirAll(uploadDir, 0o755)：失败即 500，不尝试继续
        if (!dir.isDirectory && !dir.mkdirs()) {
            reply(response, 500, UploadResult(message = "上传目录不可用"))
            return
        }

        val transfer = bandwidth?.open(request.remoteAddr, Direction.UPLOAD)
        try {
            val limit = BodyLimit(request.body, maxBytes)
            val body: InputStream = if (transfer == null) limit else throttle(limit, transfer)
            val boundary = MultipartStream.boundaryOf(request.header("Content-Type"))
            if (boundary == null) {
                // Go 在这条路径上拿到的是 ErrNotMultipart，同样落到 413
                parseFailed(response, limit)
                return
            }
            val multipart = MultipartStream(boundary, maxMemory, maxBytes, tempDir)
            val parts = try {
                multipart.parse(body)
            } catch (e: IOException) {
                parseFailed(response, limit)
                return
            } catch (e: RuntimeException) {
                parseFailed(response, limit)
                return
            }
            try {
                saveAll(dir, parts, response)
            } finally {
                multipart.removeAll()
            }
        } finally {
            transfer?.close()
        }
    }

    // ---- 落盘 ----

    private fun saveAll(dir: File, parts: List<MultipartStream.Part>, response: HttpResponse) {
        // Go 的 `ReadForm` 先把 `filename == ""` 的分片当成普通表单值，只有带文件名的才进 File 集合
        val files = parts.filter { it.name == FILE_FIELD && it.filename.isNotEmpty() }
        if (files.isEmpty()) {
            reply(response, 400, UploadResult(message = "未选择任何文件"))
            return
        }
        val saved = ArrayList<String>()
        val failed = ArrayList<String>()
        for (part in files) {
            try {
                saved.add(save(dir, part))
            } catch (e: Exception) {
                // 与 Go 的 `%s（%v）` 同形：基名 + 全角括号里的原因
                failed.add(PathUtil.fileBase(part.filename) + "（" + (e.message ?: "") + "）")
            }
        }
        val result = when {
            saved.isNotEmpty() && failed.isEmpty() -> UploadResult(true, "上传成功", saved, failed.takeIf { it.isNotEmpty() })
            saved.isNotEmpty() -> UploadResult(true, "部分文件上传成功", saved, failed)
            else -> UploadResult(false, "上传失败", null, failed)
        }
        reply(response, 200, result)
    }

    /** 对应 `saveUploadedFile`：只取基名防穿越，重名自动追加序号；失败抛异常由上层拼进 `failed` */
    private fun save(dir: File, part: MultipartStream.Part): String {
        val base = PathUtil.fileBase(part.filename)
        if (base.isEmpty() || base == "." || base == ".." || base == SEPARATOR) {
            throw IllegalName("非法文件名")
        }
        val target = uniqueFilePath(File(dir, base))
        part.open().use { source ->
            target.outputStream().use { destination -> source.copyTo(destination, COPY_BUFFER) }
        }
        return target.name
    }

    /** 对应 `uniqueFilePath`：已存在就插 `(1)`、`(2)`……直到不冲突 */
    private fun uniqueFilePath(target: File): File {
        if (!target.exists()) return target
        val ext = ext(target.name)
        val stem = target.name.removeSuffix(ext)
        var index = 1
        while (true) {
            val candidate = File(target.parentFile, "$stem($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    // ---- 响应 ----

    private fun parseFailed(response: HttpResponse, limit: BodyLimit) {
        // Go 的 MaxBytesReader 命中上限时会 setHeader("Connection", "close")：连接已无法重新对齐
        if (limit.exceeded) response.closeAfter = true
        reply(response, 413, UploadResult(message = "上传解析失败或文件过大"))
    }

    /**
     * 对应 `writeUploadJSON`：`Content-Type` 固定为 JSON，长度交给成帧层自动补
     * （≤2048 字节时 Go 也会写 `Content-Length`，见 [HttpResponse.body]）。
     */
    private fun reply(response: HttpResponse, status: Int, result: UploadResult) {
        response.status = status
        response.header("Content-Type", "application/json; charset=utf-8")
        response.write(encode(result))
    }

    /** `uploadResult{ok,message,saved,failed}`：字段顺序与 `json.Encoder` 一致，nil 切片写 `null` */
    private fun encode(result: UploadResult): ByteArray {
        val json = GoJsonWriter()
        json.beginObject()
        json.name("ok")
        json.value(result.ok)
        json.name("message")
        json.value(result.message)
        json.name("saved")
        if (result.saved == null) json.nullValue() else writeArray(json, result.saved)
        json.name("failed")
        if (result.failed == null) json.nullValue() else writeArray(json, result.failed)
        json.endObject()
        return json.finish()
    }

    private fun writeArray(json: GoJsonWriter, values: List<String>) {
        json.beginArray()
        for (value in values) json.value(value)
        json.endArray()
    }

    private data class UploadResult(
        val ok: Boolean = false,
        val message: String = "",
        val saved: List<String>? = null,
        val failed: List<String>? = null,
    )

    private class IllegalName(message: String) : Exception(message)

    // ---- 请求体 ----

    /**
     * Go `http.MaxBytesReader`：读完 [max] 字节后再读就报错，并置 [exceeded]
     * （对应 `requestTooLarge()`——响应要带 `Connection: close`）。
     */
    private class BodyLimit(private val input: InputStream, private val max: Long) : InputStream() {

        var exceeded: Boolean = false
            private set

        private var left = max

        override fun read(): Int {
            if (left <= 0) throw tooLarge()
            val b = input.read()
            if (b < 0) return -1
            left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) throw tooLarge()
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n.toLong()
            return n
        }

        private fun tooLarge(): IOException {
            exceeded = true
            return IOException("http: request body too large")
        }
    }

    /** `transfer.Reader(...)` 的等价物：每读出一块就按字节数取令牌 */
    private fun throttle(input: InputStream, limiter: RateLimiter): InputStream =
        object : FilterInputStream(input) {
            override fun read(): Int {
                val b = super.read()
                if (b >= 0) limiter.acquire(1)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) limiter.acquire(n)
                return n
            }
        }

    private companion object {
        /** 与 `handleFileUpload` 里 `MultipartForm.File["file"]` 的字段名一致 */
        const val FILE_FIELD = "file"

        /** Go 的 `filepath.Separator`：Windows 下是反斜杠，其余平台是斜杠 */
        val SEPARATOR: String = File.separator

        /** `filepath.Ext`：最后一个点到结尾；点在分隔符前或无点则为空 */
        fun ext(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot < 0) "" else name.substring(dot)
        }

        const val COPY_BUFFER = 64 * 1024
    }
}
