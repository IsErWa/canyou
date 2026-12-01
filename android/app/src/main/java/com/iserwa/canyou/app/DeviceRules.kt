package com.iserwa.canyou.app

import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * A2-12：`internal/device/device.go` 的逐函数移植。门禁、聊天、上传命名都走这里，
 * 任何一条判断走样都会让两端对同一份输入给出不同的设备资料。
 *
 * 几处必须照 Go 而不能图省事的地方：
 * - `unicode.IsControl` 只管 Cc（0x00–0x1F、0x7F–0x9F），不是「所有不可见字符」；
 * - `strings.TrimSpace` 用的是 Unicode 的 White_Space 属性（含 U+00A0），
 *   比 Kotlin 的 `Char.isWhitespace()` 宽，所以自己实现；
 * - `utf8.ValidString` 会拒绝孤立代理，而 Kotlin 的 `String` 允许它存在。
 */
object DeviceRules {

    /** 头像底色数量，`color` 取值 0..7；-1 表示未分配（见 `SqliteSchema` 的默认值） */
    const val AVATAR_COLORS = 8

    /** 设备名长度上限（按 rune 计，不是 UTF-16 单元） */
    const val MAX_NAME_RUNES = 32

    /** 设备名合法：1–32 个 rune、无控制字符、是合法 UTF-8 */
    fun validName(name: String): Boolean {
        if (!validUtf8(name)) return false
        val count = name.codePointCount(0, name.length)
        if (count < 1 || count > MAX_NAME_RUNES) return false
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (isControl(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /**
     * 设备指纹：8–64 位小写十六进制（当前前端是双种子 cyrb53 拼成的 26 位）。
     * 注意是按**字节**判长度，与 Go 的 `len(id)` 一致。
     */
    fun validId(id: String): Boolean {
        if (id.length < 8 || id.length > 64) return false
        for (c in id) {
            if (c !in '0'..'9' && c !in 'a'..'f') return false
        }
        return true
    }

    fun validTheme(theme: String): Boolean = theme == "dark" || theme == "light" || theme == "system"

    /** 登记时随机分配预设底色索引（0..7）；取不到随机源时回落 0，与 Go 一致 */
    fun randomAvatarColor(): Int = try {
        RANDOM.nextInt(AVATAR_COLORS)
    } catch (e: RuntimeException) {
        0
    }

    /** 清洗上报设备名：逐 rune 去控制字符、最多留 32 个、再去首尾空白 */
    fun sanitizeName(name: String): String {
        val out = StringBuilder()
        var count = 0
        var i = 0
        while (i < name.length && count < MAX_NAME_RUNES) {
            val cp = name.codePointAt(i)
            i += Character.charCount(cp)
            if (isControl(cp)) continue
            out.appendCodePoint(cp)
            count++
        }
        return trimSpace(out.toString())
    }

    /**
     * 去掉名字末尾堆叠的 IP 尾缀段（`-1–3 位数字`），如 `电脑-76-76-76` → `电脑`。
     * 旧前端会把带尾缀的登记名存成本地昵称，重新登记时再拼一次尾缀，名字越叠越长。
     */
    fun stripIpTails(name: String): String {
        var value = name
        while (true) {
            val index = value.lastIndexOf('-')
            if (index < 0) break
            val segment = value.substring(index + 1)
            if (segment.isEmpty() || utf8Length(segment) > 3) break
            if (!digitOnly(segment)) break
            value = value.substring(0, index)
        }
        return value.trimEnd('-')
    }

    /**
     * 把客户端 IPv4 最后一段（1–3 位数字）拼到设备名后，区分同网段同类设备。
     * 非 IPv4（IPv6、主机名）或尾段异常时**原样返回 name**（连清洗都不做，Go 如此）。
     */
    fun withIpTail(name: String, remoteAddr: String): String {
        val host = splitHostPort(remoteAddr) ?: remoteAddr
        val index = host.lastIndexOf('.')
        if (index < 0) return name
        val tail = host.substring(index + 1)
        if (tail.isEmpty() || utf8Length(tail) > 3) return name
        if (!digitOnly(tail)) return name
        val base = stripIpTails(sanitizeName(name)).ifEmpty { "设备" }
        return "$base-$tail"
    }

    /** Go 的 `device.PeerIP`：`SplitHostPort` 成功取主机段，失败原样返回 `RemoteAddr` */
    fun peerIp(remoteAddr: String): String = splitHostPort(remoteAddr) ?: remoteAddr

    /**
     * Go `net.SplitHostPort` 的常用形态：`host:port` 与 `[v6]:port` 成功，其余（缺端口、多个冒号）失败。
     * 端口内容不校验数字 —— Go 也不校验（只负责切分）。
     */
    private fun splitHostPort(addr: String): String? {
        if (addr.startsWith("[")) {
            val end = addr.indexOf(']')
            if (end < 0) return null
            val rest = addr.substring(end + 1)
            if (!rest.startsWith(":") || rest.length < 2) return null
            return addr.substring(1, end)
        }
        val last = addr.lastIndexOf(':')
        if (last < 0) return null
        if (addr.indexOf(':') != last) return null
        return addr.substring(0, last)
    }

    /** Unicode Cc：`unicode.IsControl` 的判定范围 */
    private fun isControl(cp: Int): Boolean =
        cp <= 0x1F || cp in 0x7F..0x9F

    /** `unicode.IsDigit`：Unicode 的 Nd 类（含非 ASCII 数字，如全角、阿拉伯-印度数字） */
    private fun digitOnly(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isDigit(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /** Go 的 `len(s)` 是字节数：尾缀长度按 UTF-8 字节计，不是 UTF-16 单元 */
    private fun utf8Length(text: String): Int = text.toByteArray(StandardCharsets.UTF_8).size

    /** Go `strings.TrimSpace`：按 Unicode White_Space 属性去首尾，比 `Char.isWhitespace` 宽。
     *  聊天消息与改名的「先 TrimSpace 再校验」用的也是它。 */
    fun trimSpace(text: String): String {
        var start = 0
        while (start < text.length) {
            val cp = text.codePointAt(start)
            if (!isSpace(cp)) break
            start += Character.charCount(cp)
        }
        var end = text.length
        while (end > start) {
            val cp = text.codePointBefore(end)
            if (!isSpace(cp)) break
            end -= Character.charCount(cp)
        }
        return text.substring(start, end)
    }

    private fun isSpace(cp: Int): Boolean = when {
        cp in 0x09..0x0D -> true
        cp == 0x20 || cp == 0x85 || cp == 0xA0 -> true
        cp == 0x1680 -> true
        cp in 0x2000..0x200A -> true
        cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000 -> true
        else -> false
    }

    /** Go `utf8.ValidString`：拒绝孤立代理与超范围码点 */
    fun validUtf8(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return false
                i += 2
                continue
            }
            if (c.isLowSurrogate()) return false
            i++
        }
        return true
    }

    private val RANDOM = SecureRandom()
}
