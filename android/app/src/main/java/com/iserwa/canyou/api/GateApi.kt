package com.iserwa.canyou.api

import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.HttpServer
import com.iserwa.canyou.store.DeviceRepository
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * A2-11：`internal/gate/gate.go` 的移植 —— 设备门禁与 `/gate/` 下的一组接口。
 *
 * 语义一条都不改：
 * - 密码用 SHA-256 hex 存储、`subtle.ConstantTimeCompare` 的等价物做常量时间比较；
 * - `/gate/` 前缀永远可达（自身就是放行入口）；未设密码时全部直通；
 * - 未授权的整页导航（GET + `Accept: text/html`）改投密码页，其余一律 403；
 * - `check` 只读不写、`theme` 不补建设备、库错误一律 500 且不得虚报成功；
 * - 授权缓存以库为准：读写成功后同步，读失败就删缓存。
 *
 * 页面渲染由构造参数注入（A2-16 的 `IndexRenderer`），这样 A2-11 在没有 WebView 的
 * 环境下也能对拍；`/favicon.ico` 与门禁关闭时的直通同样保留。
 */
class GateApi(
    private val devices: DeviceRepository,
    /** 与 Go 的 `gate.version` 一致：密码页需要展示版本号（A2-16 的 `IndexRenderer` 取用） */
    val version: String,
    private val renderPage: (HttpRequest) -> ByteArray,
) {

    private val lock = Any()
    private var passwordHash: String = ""
    private val allowed = HashMap<String, Boolean>()

    init {
        // 启动时从库重建名单；格式损坏的存量行直接忽略（Go 的 load() 同样只记日志）
        try {
            for (did in devices.allowedIds()) {
                if (DeviceRules.validId(did)) allowed[did] = true
            }
        } catch (e: Exception) {
            // 读失败时名单为空：等价于 Go 里 load() 返回错误后继续跑
        }
    }

    /** 热更新密码哈希，立即生效；已授权名单保持不变 */
    fun setPasswordHash(hash: String) {
        synchronized(lock) { passwordHash = hash }
    }

    fun enabled(): Boolean = synchronized(lock) { passwordHash.isNotEmpty() }

    /** 包在共享处理器外层：门禁接口与关闭态直通，其余按名单放行 */
    fun wrap(next: HttpServer.Handler): HttpServer.Handler = HttpServer.Handler { request, response ->
        val path = request.decodedPath()
        if (path.startsWith("/gate/")) {
            serveApi(request, response)
            return@Handler
        }
        if (!enabled() || path == "/favicon.ico") {
            next.handle(request, response)
            return@Handler
        }
        val did = deviceId(request)
        if (did.isNotEmpty() && approved(did)) {
            next.handle(request, response)
            return@Handler
        }
        if (isNavigation(request)) {
            servePage(request, response)
            return@Handler
        }
        httpError(response, 403, "该设备尚未通过访问验证")
    }

    // ---- 放行判定 ----

    private fun approved(did: String): Boolean = synchronized(lock) { allowed[did] == true }

    private fun checkPassword(password: String): Boolean {
        val hash = synchronized(lock) { passwordHash }
        if (hash.isEmpty()) return true
        val sum = MessageDigest.getInstance("SHA-256").digest(password.toByteArray(StandardCharsets.UTF_8))
        return MessageDigest.isEqual(hash.toByteArray(StandardCharsets.UTF_8), hex(sum).toByteArray(StandardCharsets.UTF_8))
    }

    /** header → `?did=`（从后往前取有效值）→ `?id=`；格式非法一律视为缺失 */
    private fun deviceId(request: HttpRequest): String {
        val header = request.header("X-Device-ID")
        if (header != null && DeviceRules.validId(header)) return header
        for (value in request.queryValues("did").asReversed()) {
            if (DeviceRules.validId(value)) return value
        }
        val candidate = request.queryParam("id")
        if (candidate != null && DeviceRules.validId(candidate)) return candidate
        return ""
    }

    /** 仅整页 GET 进入密码页；WebSocket 握手与 fetch/XHR 一律 403 */
    private fun isNavigation(request: HttpRequest): Boolean {
        if (request.method != "GET") return false
        if (!request.header("Upgrade").isNullOrEmpty()) return false
        return request.header("Accept")?.contains("text/html") == true
    }

    private fun servePage(request: HttpRequest, response: HttpResponse) {
        val html = try {
            renderPage(request)
        } catch (e: Exception) {
            // Go 侧响应已部分写出，只记日志；等价处理是保持已写内容、不再追加
            return
        }
        response.header("Content-Type", "text/html; charset=utf-8")
        response.header("Cache-Control", "no-store")
        response.write(html)
    }

    // ---- 设备资料 ----

    private class Info(val id: Long, val name: String, val theme: String)

    /** 读取设备资料；主题非法回落 `system`（Go 的 deviceInfo 同） */
    private fun deviceInfo(did: String): Info? {
        val record = devices.info(did) ?: return null
        val theme = if (DeviceRules.validTheme(record.theme)) record.theme else "system"
        return Info(record.id, record.name, theme)
    }

    /** 先查库，仅在记录缺失时登记；读取成功后才同步缓存 */
    private fun authorize(did: String, name: String, remoteAddr: String): Info? {
        synchronized(lock) {
            val existing = try {
                deviceInfo(did)
            } catch (e: Exception) {
                syncAllowed(did, false)
                throw e
            }
            if (existing != null) {
                syncAllowed(did, true)
                return existing
            }
            devices.register(
                did = did,
                name = DeviceRules.withIpTail(name, remoteAddr),
                color = DeviceRules.randomAvatarColor(),
                authorizedAt = GoTime.nowRfc3339(),
            )
            val created = deviceInfo(did)
            syncAllowed(did, created != null)
            return created
        }
    }

    /** 只读设备记录并同步缓存，不创建记录 */
    private fun checkDevice(did: String): Info? {
        synchronized(lock) {
            val info = deviceInfo(did)
            syncAllowed(did, info != null)
            return info
        }
    }

    /** 调用方持有锁 */
    private fun syncAllowed(did: String, present: Boolean) {
        if (present) allowed[did] = true else allowed.remove(did)
    }

    // ---- /gate/* ----

    private class Body {
        var did: String = ""
        var password: String = ""
        var name: String = ""
        var theme: String = ""
    }

    private fun serveApi(request: HttpRequest, response: HttpResponse) {
        if (request.method != "POST") {
            httpError(response, 405, "方法不允许")
            return
        }
        response.header("Cache-Control", "no-store")
        val body = try {
            readBody(request.body)
        } catch (e: Exception) {
            writeGateJson(response, 400, allowedMessage("请求格式错误"))
            return
        }
        when (request.decodedPath()) {
            "/gate/check" -> {
                if (!DeviceRules.validId(body.did)) {
                    writeGateJson(response, 400, allowedMessage("设备标识无效，请刷新页面重试"))
                    return
                }
                val info = try {
                    checkDevice(body.did)
                } catch (e: Exception) {
                    writeGateJson(response, 500, allowedMessage("读取设备资料失败，请重试"))
                    return
                }
                if (info == null) {
                    // requiresPassword 只在这里出现；键序按字典序
                    writeGateJson(response, 200, mapOf("ok" to false, "allowed" to false, "requiresPassword" to enabled()))
                    return
                }
                writeGateJson(response, 200, allowedDevice(info, body.did))
            }

            "/gate/unlock" -> {
                if (!DeviceRules.validId(body.did)) {
                    writeGateJson(response, 403, mapOf("ok" to false, "message" to "设备标识无效，请刷新页面重试"))
                    return
                }
                if (!checkPassword(body.password)) {
                    writeGateJson(response, 403, mapOf("ok" to false, "message" to "密码错误，请重试"))
                    return
                }
                val info = try {
                    authorize(body.did, body.name, request.remoteAddr)
                } catch (e: Exception) {
                    writeGateJson(response, 500, allowedMessage("设备授权失败，请重试"))
                    return
                }
                if (info == null) {
                    writeGateJson(response, 500, allowedMessage("设备授权失败，请重试"))
                    return
                }
                writeGateJson(response, 200, allowedDevice(info, body.did))
            }

            "/gate/theme" -> {
                if (!DeviceRules.validId(body.did) || !DeviceRules.validTheme(body.theme)) {
                    writeGateJson(response, 400, mapOf("ok" to false, "message" to "设备标识或主题选项无效"))
                    return
                }
                if (enabled() && !approved(body.did)) {
                    writeGateJson(response, 403, mapOf("ok" to false, "message" to "该设备尚未通过访问验证"))
                    return
                }
                val saved = try {
                    devices.setTheme(body.did, body.theme)
                } catch (e: Exception) {
                    writeGateJson(response, 500, mapOf("ok" to false, "message" to "主题保存失败，请重试"))
                    return
                }
                if (!saved) {
                    writeGateJson(response, 403, mapOf("ok" to false, "message" to "设备未登记，请刷新页面重新授权"))
                    return
                }
                writeGateJson(response, 200, mapOf("ok" to true, "theme" to body.theme))
            }

            else -> httpError(response, 404, "未找到")
        }
    }

    private fun allowedMessage(message: String): Map<String, Any> =
        mapOf("ok" to false, "allowed" to false, "message" to message)

    private fun allowedDevice(info: Info, did: String): Map<String, Any> =
        mapOf("ok" to true, "allowed" to true, "id" to info.id, "did" to did, "name" to info.name, "theme" to info.theme)

    // ---- 请求体 ----

    private fun readBody(input: InputStream): Body {
        val out = ByteArrayOutputStream(64)
        val buffer = ByteArray(4096)
        var remaining = MAX_BODY_BYTES
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (n <= 0) break
            out.write(buffer, 0, n)
            remaining -= n
        }
        val body = Body()
        GateScan(String(out.toByteArray(), StandardCharsets.UTF_8)).fill(body)
        return body
    }

    /**
     * 极小的 JSON 解码器：只认 `{"did":string,"password":string,"name":string,"theme":string}`。
     * 与 `json.Decoder` 对齐的几点：`null` 进 string 字段不报错（保持零值）、重复键后值覆盖前值、
     * 未知键整体跳过、对象之后的尾随内容不再读（Decode 只取第一个值）。
     */
    private class GateScan(private val text: String) {

        private var i = 0

        fun fill(body: Body) {
            skipSpace()
            // `json.Decoder.Decode(&struct)` 遇到顶层 `null` 是「不赋值、不算错」，保持零值
            if (peek() == 'n') {
                readLiteral("null")
                return
            }
            expect('{')
            skipSpace()
            if (peek() == '}') {
                i++
                return
            }
            while (true) {
                skipSpace()
                val key = readString()
                skipSpace()
                expect(':')
                skipSpace()
                when (key) {
                    "did" -> body.did = readNullableString() ?: body.did
                    "password" -> body.password = readNullableString() ?: body.password
                    "name" -> body.name = readNullableString() ?: body.name
                    "theme" -> body.theme = readNullableString() ?: body.theme
                    else -> skipValue()
                }
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        private fun readNullableString(): String? {
            if (peek() == 'n') {
                readLiteral("null")
                return null
            }
            return readString()
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = peek()
                i++
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> sb.append(readEscape())
                    // 裸控制字符在 JSON 里非法；Go 的解码器同样拒绝
                    c < ' ' -> throw IllegalStateException("非法控制字符")
                    else -> sb.append(c)
                }
            }
        }

        private fun readEscape(): String {
            val c = peek()
            i++
            return when (c) {
                '"' -> "\""
                '\\' -> "\\"
                '/' -> "/"
                'b' -> "\b"
                'f' -> "\u000c"
                'n' -> "\n"
                'r' -> "\r"
                't' -> "\t"
                'u' -> readUnicodeEscape()
                else -> throw IllegalStateException("非法转义")
            }
        }

        /**
         * `\uXXXX`：成对代理合并成一个码点；孤立代理写 U+FFFD（且不吞后一个转义）——
         * 这正是 `encoding/json` 的 `unquote` 行为，否则上报名里会出现 Java 的孤立代理。
         */
        private fun readUnicodeEscape(): String {
            val code = readHex4()
            if (code in 0xD800..0xDBFF) {
                if (i + 1 < text.length && text[i] == '\\' && text[i + 1] == 'u') {
                    val save = i
                    i += 2
                    if (i + 4 <= text.length) {
                        val low = hex4At(i)
                        if (low != null && low in 0xDC00..0xDFFF) {
                            i += 4
                            return String(Character.toChars(0x10000 + ((code - 0xD800) shl 10) + (low - 0xDC00)))
                        }
                    }
                    i = save
                }
                return "\ufffd"
            }
            if (code in 0xDC00..0xDFFF) return "\ufffd"
            return code.toChar().toString()
        }

        private fun readHex4(): Int {
            if (i + 4 > text.length) throw IllegalStateException("非法转义")
            val code = hex4At(i) ?: throw IllegalStateException("非法转义")
            i += 4
            return code
        }

        /** 四个十六进制数字；有任何非十六进制字符返回 null */
        private fun hex4At(at: Int): Int? {
            var value = 0
            for (k in at until at + 4) {
                val digit = Character.digit(text[k], 16)
                if (digit < 0) return null
                value = (value shl 4) or digit
            }
            return value
        }

        private fun skipValue() {
            when (peek()) {
                '{' -> skipObject()
                '[' -> skipArray()
                '"' -> readString()
                't' -> readLiteral("true")
                'f' -> readLiteral("false")
                'n' -> readLiteral("null")
                else -> readNumber()
            }
        }

        private fun skipObject() {
            expect('{')
            skipSpace()
            if (peek() == '}') {
                i++
                return
            }
            while (true) {
                skipSpace()
                readString()
                skipSpace()
                expect(':')
                skipSpace()
                skipValue()
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        private fun skipArray() {
            expect('[')
            skipSpace()
            if (peek() == ']') {
                i++
                return
            }
            while (true) {
                skipSpace()
                skipValue()
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        private fun readNumber() {
            val start = i
            if (i < text.length && text[i] == '-') i++
            while (i < text.length && text[i] in '0'..'9') i++
            if (i < text.length && (text[i] == '.' || text[i] == 'e' || text[i] == 'E')) {
                i++
                while (i < text.length && (text[i] in '0'..'9' || text[i] == '+' || text[i] == '-' || text[i] == '.' || text[i] == 'e' || text[i] == 'E')) i++
            }
            if (i == start) throw IllegalStateException("非法数字")
        }

        private fun readLiteral(word: String) {
            if (i + word.length > text.length || text.substring(i, i + word.length) != word) {
                throw IllegalStateException("非法字面量")
            }
            i += word.length
        }

        private fun skipSpace() {
            while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\r' || text[i] == '\n')) i++
        }

        private fun peek(): Char {
            if (i >= text.length) throw IllegalStateException("JSON 截断")
            return text[i]
        }

        private fun expect(c: Char) {
            if (peek() != c) throw IllegalStateException("期望 $c")
            i++
        }
    }

    // ---- 响应体 ----

    private fun writeGateJson(response: HttpResponse, status: Int, value: Map<String, Any>) {
        response.status = status
        response.header("Content-Type", "application/json; charset=utf-8")
        response.write(gateJson(value))
    }

    /** `map[string]any` 经 `encoding/json` 序列化：**键按字典序**，值按类型分派 */
    private fun gateJson(value: Map<String, Any>): ByteArray {
        val json = GoJsonWriter()
        json.beginObject()
        for (key in value.keys.sorted()) {
            json.name(key)
            when (val item = value[key]) {
                is Boolean -> json.value(item)
                is Long -> json.value(item)
                is Int -> json.value(item.toLong())
                is String -> json.value(item)
                else -> throw IllegalStateException("不支持的类型: $item")
            }
        }
        json.endObject()
        return json.finish()
    }

    companion object {

        /** Go 的 `http.MaxBytesReader(writer, request.Body, 1<<16)` */
        const val MAX_BODY_BYTES = 1 shl 16

        private const val HEX = "0123456789abcdef"

        /** `encoding/hex.EncodeToString` 的等价物（小写） */
        fun hex(bytes: ByteArray): String {
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xff
                out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
            }
            return out.toString()
        }
    }
}
