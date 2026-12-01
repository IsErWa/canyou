package com.iserwa.canyou.config

import com.iserwa.canyou.api.GoJsonWriter
import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.bandwidth.BandwidthLimits
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * A2-14：`internal/config/config.go` 的移植 —— 跨启动保留的用户配置。
 *
 * 字段名、默认值与归一规则一条不改：
 * - 端口为空回 `8080`；`zip_mode` 只有 `deflate` 被认可，其余（含空/非法）一律归一成 `store`；
 * - 限速四项默认 10 MB/s，`0` 表示该层该方向不限速；
 * - 密码明文与哈希并存（明文仅供界面回显与复制，门禁校验仍走哈希）。
 *
 * 唯一的平台差异是**文件位置**：PC 用 `%AppData%/Canyou/config.json`，这里由
 * [AppConfigStore] 的构造参数给（App 私有目录），对拍时传临时目录。
 */
data class AppConfig(
    val bandwidth: BandwidthLimits = BandwidthLimits.defaults(),
    val directory: String = "",
    val uploadDirectory: String = "",
    val port: String = DEFAULT_PORT,
    val selectedIp: String = "",
    /** 访问密码的 SHA-256 hex；空表示未设密码 */
    val passwordHash: String = "",
    /** 访问密码明文，仅供界面回显与复制 */
    val password: String = "",
    /** 多文件打包模式：`store`（默认，可预报总大小）或 `deflate` */
    val zipMode: String = ZIP_MODE_STORE,
) {

    fun validate(): String? = bandwidth.validate()

    companion object {
        /** `config.DefaultPort`：新配置与桌面输入框共用 */
        const val DEFAULT_PORT = "8080"
    }
}

/** `config.ZipModeStore` / `ZipModeDeflate` */
const val ZIP_MODE_STORE = "store"
const val ZIP_MODE_DEFLATE = "deflate"

/** `config.HashAccessPassword`：空串保持为空，代表不设密码 */
fun hashAccessPassword(plain: String): String {
    if (plain.isEmpty()) return ""
    val sum = MessageDigest.getInstance("SHA-256").digest(plain.toByteArray(StandardCharsets.UTF_8))
    val out = StringBuilder(sum.size * 2)
    for (b in sum) {
        val v = b.toInt() and 0xFF
        out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
    }
    return out.toString()
}

/** 解析失败的文案就是 `config.ParseBandwidthRate` 的那一条，原样透出给界面 */
const val BANDWIDTH_RATE_INVALID = "请输入 0–10000 之间的 MB/s 数值，最多六位小数；0 表示不限速"

/**
 * `config.ParseBandwidthRate`：精确解析十进制 MB/s，不通过浮点数舍入字节数。
 *
 * 规则逐条照抄：先去首尾空白；按 `.` 最多切成两段，每段非空且全是 ASCII 数字；
 * 整数部分 ≤ 10000，小数部分 ≤ 6 位（右补零成 6 位），结果 ≤ 10000 MB/s。
 * 失败抛 [IllegalStateException]（文案见 [BANDWIDTH_RATE_INVALID]）。
 */
fun parseBandwidthRate(text: String): Long {
    // `strings.TrimSpace` 按 Unicode White_Space 去首尾（`Char.isWhitespace` 与此不一致）
    val trimmed = DeviceRules.trimSpace(text)
    val parts = trimmed.split('.')
    if (parts.size > 2 || parts[0].isEmpty()) throw IllegalStateException(BANDWIDTH_RATE_INVALID)
    for (part in parts) {
        if (part.isEmpty()) throw IllegalStateException(BANDWIDTH_RATE_INVALID)
        for (ch in part) {
            if (ch < '0' || ch > '9') throw IllegalStateException(BANDWIDTH_RATE_INVALID)
        }
    }
    val whole = parts[0].toLongOrNull() ?: throw IllegalStateException(BANDWIDTH_RATE_INVALID)
    if (whole > 10000L) throw IllegalStateException(BANDWIDTH_RATE_INVALID)
    var fraction = 0L
    if (parts.size == 2) {
        if (parts[1].length > 6) throw IllegalStateException(BANDWIDTH_RATE_INVALID)
        val padded = parts[1] + "0".repeat(6 - parts[1].length)
        fraction = padded.toLongOrNull() ?: throw IllegalStateException(BANDWIDTH_RATE_INVALID)
    }
    val rate = whole * 1_000_000L + fraction
    if (rate > BandwidthLimits.MAX_RATE) throw IllegalStateException(BANDWIDTH_RATE_INVALID)
    return rate
}

/** `config.FormatBandwidthRate`：整数秒/兆每秒去小数点，小数部分去掉尾零 */
fun formatBandwidthRate(rate: Long): String {
    val whole = (rate / 1_000_000L).toString()
    val fraction = rate % 1_000_000L
    if (fraction == 0L) return whole
    val digits = fraction.toString().padStart(6, '0').trimEnd('0')
    return "$whole.$digits"
}

/**
 * 配置文件的读写。PC 版自己拼 `%AppData%/Canyou/config.json`，安卓侧把这个路径作为参数，
 * 语义不变：目录不存在时创建、文件缺失或损坏时回退默认值、写盘前先校验限速。
 */
class AppConfigStore(private val file: File) {

    /**
     * `config.LoadAppConfig`：文件缺失或读失败时**提前返回**，连端口/zip_mode 的归一都不做
     * （PC 版此处 `return config` 早于归一，所以新装机器读到的 `zip_mode` 是空串；
     * 使用方一律按「非 deflate 即 store」处理，落地无差别）。文件在但内容损坏时，
     * 归一照常执行，所以 `zip_mode` 会回到 `store`。
     */
    fun load(): AppConfig {
        if (!file.isFile) return newInstall()
        val text = try {
            String(file.readBytes(), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            return newInstall()
        }
        return AppConfigJson.decode(text)
    }

    /** `%AppData%` 下没有配置文件时的初值：端口默认、限速默认、`zip_mode` 留空 */
    private fun newInstall(): AppConfig =
        AppConfig(bandwidth = BandwidthLimits.defaults(), port = AppConfig.DEFAULT_PORT, zipMode = "")

    /** `AppConfig.Save`：先校验限速（失败抛出且不落盘），再按 `MarshalIndent` 的形状写盘 */
    fun save(config: AppConfig) {
        val invalid = config.validate()
        if (invalid != null) throw IllegalStateException(invalid)
        val parent = file.absoluteFile.parentFile
        if (parent != null && !parent.isDirectory) parent.mkdirs()
        file.writeBytes(AppConfigJson.encode(config))
    }
}

private const val HEX = "0123456789abcdef"

/**
 * 配置文件的 JSON 形状。
 *
 * 写：逐字节对位 `json.MarshalIndent(config, "", "  ")` —— 字段按结构体声明顺序、
 * 两空格缩进、`": "` 分隔、末尾**没有**换行、字符串走 `encoding/json` 的转义（含 HTML 转义）。
 *
 * 读：对位 `json.Unmarshal` 的几条口径（K-40）：键名大小写不敏感、重复键后值覆盖前值、
 * 值为 `null` 时字段保持原值、未知键整体跳过、类型不符只记错不中断、顶层 `null` 不赋值。
 * 限速对象额外有一条自己的规则（`BandwidthLimits.UnmarshalJSON`）：解析或校验失败时
 * **四项一起清零**（表示不限速），而不是回默认的 10 MB/s。
 */
object AppConfigJson {

    fun encode(config: AppConfig): ByteArray {
        val out = StringBuilder(512)
        out.append("{\n")
        out.append("  \"bandwidth\": {\n")
        out.append("    \"per_ip_upload_bytes_per_second\": ").append(config.bandwidth.perIpUpload).append(",\n")
        out.append("    \"per_ip_download_bytes_per_second\": ").append(config.bandwidth.perIpDownload).append(",\n")
        out.append("    \"total_upload_bytes_per_second\": ").append(config.bandwidth.totalUpload).append(",\n")
        out.append("    \"total_download_bytes_per_second\": ").append(config.bandwidth.totalDownload).append("\n")
        out.append("  },\n")
        out.append("  \"directory\": ").append(quote(config.directory)).append(",\n")
        out.append("  \"upload_directory\": ").append(quote(config.uploadDirectory)).append(",\n")
        out.append("  \"port\": ").append(quote(config.port)).append(",\n")
        out.append("  \"selected_ip\": ").append(quote(config.selectedIp)).append(",\n")
        out.append("  \"password_hash\": ").append(quote(config.passwordHash)).append(",\n")
        out.append("  \"password\": ").append(quote(config.password)).append(",\n")
        out.append("  \"zip_mode\": ").append(quote(config.zipMode)).append("\n")
        out.append("}")
        return out.toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun decode(text: String): AppConfig = ConfigScan(text).fill(AppConfig())

    /** 借用 `GoJsonWriter` 的转义（HTML 转义、U+2028/29、控制字符），再去掉它不加的包裹以外的东西 */
    private fun quote(text: String): String =
        String(GoJsonWriter().apply { value(text) }.toByteArray(), StandardCharsets.UTF_8)

    private class ConfigScan(private val text: String) {

        private var i = 0

        fun fill(initial: AppConfig): AppConfig {
            // 先按 `json.Unmarshal` 的 `checkValid` 口径扫完整份输入：截断、顶层不是对象、
            // 尾随内容（如 `{...} {...}`）都算语法错误，此时一个字段都不赋值。
            var config = initial
            try {
                skipSpace()
                config = when (peekOrNull()) {
                    null -> throw IllegalStateException("空输入")
                    '{' -> readObject(config)
                    'n' -> {
                        readLiteral("null") // 顶层 null：不赋值、不算错
                        config
                    }

                    else -> throw IllegalStateException("顶层不是对象")
                }
                skipSpace()
                if (i != text.length) throw IllegalStateException("尾随内容")
            } catch (e: IllegalStateException) {
                config = initial
            }
            return normalize(config)
        }

        /** 读完之后的归一：空端口回 8080，`zip_mode` 只认 deflate */
        private fun normalize(config: AppConfig): AppConfig {
            var out = config
            if (out.port.isEmpty()) out = out.copy(port = AppConfig.DEFAULT_PORT)
            if (out.zipMode != ZIP_MODE_DEFLATE) out = out.copy(zipMode = ZIP_MODE_STORE)
            return out
        }

        private fun readObject(initial: AppConfig): AppConfig {
            var config = initial
            expect('{')
            skipSpace()
            if (peekOrNull() == '}') {
                i++
                return config
            }
            while (true) {
                skipSpace()
                val key = readString().lowercase()
                skipSpace()
                expect(':')
                skipSpace()
                config = when (key) {
                    "bandwidth" -> config.copy(bandwidth = readBandwidth())
                    "directory" -> config.copy(directory = readStringField(config.directory))
                    "upload_directory" -> config.copy(uploadDirectory = readStringField(config.uploadDirectory))
                    "port" -> config.copy(port = readStringField(config.port))
                    "selected_ip" -> config.copy(selectedIp = readStringField(config.selectedIp))
                    "password_hash" -> config.copy(passwordHash = readStringField(config.passwordHash))
                    "password" -> config.copy(password = readStringField(config.password))
                    "zip_mode" -> config.copy(zipMode = readStringField(config.zipMode))
                    else -> {
                        skipValue()
                        config
                    }
                }
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return config
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        /** 字符串字段：`null` 保持原值，其它非字符串只跳值（`json.Unmarshal` 记类型错但继续） */
        private fun readStringField(current: String): String {
            return when (peek()) {
                'n' -> {
                    readLiteral("null")
                    current
                }

                '"' -> readString()
                else -> {
                    skipValue()
                    current
                }
            }
        }

        /**
         * `BandwidthLimits.UnmarshalJSON`：先铺默认的 10 MB/s 再覆盖，任何一步失败（类型不符、
         * 校验越界、语法错误）都整体清零 —— 零值表示不限速，与「配置损坏」区分开。
         */
        private fun readBandwidth(): BandwidthLimits {
            when (peek()) {
                'n' -> {
                    readLiteral("null")
                    return BandwidthLimits.defaults()
                }

                '{' -> Unit
                else -> {
                    skipValue()
                    return BandwidthLimits()
                }
            }
            var upload = BandwidthLimits.defaults()
            var broken = false
            expect('{')
            skipSpace()
            if (peek() == '}') {
                i++
                return upload
            }
            while (true) {
                skipSpace()
                val key = readString().lowercase()
                skipSpace()
                expect(':')
                skipSpace()
                val value = try {
                    readInteger()
                } catch (e: IllegalStateException) {
                    if (i >= text.length) throw e // 截断：外层也停下来
                    broken = true
                    null
                }
                if (mismatch) broken = true
                upload = when (key) {
                    "per_ip_upload_bytes_per_second" -> if (value == null) upload else upload.copy(perIpUpload = value)
                    "per_ip_download_bytes_per_second" -> if (value == null) upload else upload.copy(perIpDownload = value)
                    "total_upload_bytes_per_second" -> if (value == null) upload else upload.copy(totalUpload = value)
                    "total_download_bytes_per_second" -> if (value == null) upload else upload.copy(totalDownload = value)
                    else -> upload
                }
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return if (!broken && upload.validate() == null) upload else BandwidthLimits()
                    }

                    else -> throw IllegalStateException("非法 JSON")
                }
            }
        }

        /** 上一次 [readInteger] 是否遇到类型不符（小数/指数/溢出/非数字） */
        private var mismatch = false

        /**
         * 整数字面量。返回 null 有两种含义：`null` 字面量（字段保持原值）与类型不符
         * （整段限速配置作废），后者会置 [mismatch]。小数、指数、溢出都按 `json.Unmarshal`
         * 的类型错处理。
         */
        private fun readInteger(): Long? {
            mismatch = false
            if (peek() == 'n') {
                readLiteral("null")
                return null
            }
            val start = i
            if (peek() == '-') i++
            val digitsStart = i
            while (i < text.length && text[i] in '0'..'9') i++
            if (i == digitsStart) {
                i = start
                skipValue()
                mismatch = true
                return null
            }
            if (i < text.length && (text[i] == '.' || text[i] == 'e' || text[i] == 'E')) {
                i = start
                skipValue()
                mismatch = true
                return null
            }
            val digits = text.substring(digitsStart, i)
            val magnitude = digits.toLongOrNull()
            val value = when {
                magnitude == null -> null
                text[start] == '-' -> -magnitude
                else -> magnitude
            }
            if (value == null) {
                i = start
                skipValue()
                mismatch = true
            }
            return value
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

        /** 成对代理合并成一个码点，孤立代理写 U+FFFD（`encoding/json` 的 `unquote` 同） */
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

        private fun peekOrNull(): Char? = if (i >= text.length) null else text[i]

        private fun peek(): Char {
            if (i >= text.length) throw IllegalStateException("JSON 截断")
            return text[i]
        }

        private fun expect(c: Char) {
            if (peek() != c) throw IllegalStateException("期望 $c")
            i++
        }
    }
}
