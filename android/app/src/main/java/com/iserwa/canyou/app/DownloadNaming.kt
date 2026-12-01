package com.iserwa.canyou.app

/**
 * A3-4 第 4 条桥接：下载落盘时的文件名。
 *
 * 服务端给的是 `Content-Disposition: attachment; filename="…"`（`share/download.go` 里按
 * RFC 5987 处理过非 ASCII），WebView 的 `DownloadListener` 把这段原样递过来。这里做三件事：
 * 1. 优先取 `filename*=UTF-8''…`（百分号解码），其次 `filename="…"`；
 * 2. 没有头就退回 URL 的最后一段；
 * 3. 去掉路径分隔符与 Windows/安卓都不接受的控制字符，防止 `../` 越界或建出坏文件。
 */
object DownloadNaming {

    fun fileName(contentDisposition: String?, url: String): String {
        val fromHeader = contentDisposition?.let { parse(it) }.orEmpty()
        val raw = fromHeader.ifEmpty { urlPathName(url) }
        val cleaned = sanitize(raw)
        return cleaned.ifEmpty { "download" }
    }

    /** `filename*=UTF-8''a%20b.zip` 优先，`filename="a b.zip"` 次之（顺序与 download.go 的写出顺序相反：读先看 RFC 5987） */
    fun parse(contentDisposition: String): String {
        val star = Regex("filename\\*\\s*=\\s*[^']*''([^;]+)", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.get(1)
        if (star != null) {
            val decoded = percentDecode(star.trim().trim('"'))
            if (decoded.isNotEmpty()) return decoded
        }
        val plain = Regex("filename\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.get(1)
        if (plain != null) return plain
        return Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun urlPathName(url: String): String {
        val path = try {
            java.net.URI.create(url).path.orEmpty()
        } catch (e: IllegalArgumentException) {
            return ""
        }
        return path.substringAfterLast('/')
    }

    private fun sanitize(name: String): String {
        val out = StringBuilder(name.length)
        for (ch in name) {
            when {
                ch == '/' || ch == '\\' -> out.append('_')
                ch.code < 0x20 || ch == ':' || ch == '*' || ch == '?' || ch == '"' ||
                    ch == '<' || ch == '>' || ch == '|' -> Unit
                else -> out.append(ch)
            }
        }
        val trimmed = out.toString().trim()
        return if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") "" else trimmed
    }

    private fun percentDecode(text: String): String {
        val out = java.io.ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '%' && i + 2 < text.length) {
                val value = text.substring(i + 1, i + 3).toIntOrNull(16)
                if (value != null) {
                    out.write(value)
                    i += 3
                    continue
                }
            }
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
