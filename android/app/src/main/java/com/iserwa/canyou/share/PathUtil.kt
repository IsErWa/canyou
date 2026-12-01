package com.iserwa.canyou.share

import java.io.File

/**
 * URL 路径的规范化，逐条对应 Go 的 `path.Clean` / `path.Base`。
 *
 * 这些语义直接决定路由判定：`net/http` 的 ServeMux 用**未解码**的 request-target 判「非规范」
 * 并回 307（见 STATUS.md K-17），FileServer 则作用在**解码后**的 `r.URL.Path` 上。
 */
object PathUtil {

    /**
     * Go 的 `path.Clean`：收敛 `.` 与 `..`、去掉结尾斜杠，绝对路径恒以 `/` 开头。
     * 传入 `"/" + urlPath` 就得到 PC 版到处在用的 `path.Clean("/"+urlPath)`。
     */
    fun clean(p: String): String {
        val abs = p.startsWith("/")
        val out = ArrayList<String>()
        for (part in p.split("/")) {
            if (part.isEmpty() || part == ".") continue
            if (part == "..") {
                if (out.isNotEmpty()) out.removeAt(out.size - 1) else if (!abs) out.add("..")
                continue
            }
            out.add(part)
        }
        val joined = out.joinToString("/")
        return if (abs) "/$joined" else if (joined.isEmpty()) "." else joined
    }

    /**
     * Go 的 ServeMux 在 `cleanPath` 之后补回结尾斜杠的版本：
     * `/files` clean 后仍是 `/files`，而 `/files/` 要保留斜杠，否则 307 目标会丢层级。
     */
    fun canonical(urlPath: String): String {
        val out = ArrayList<String>()
        var trailingSlash = false
        for (part in urlPath.split("/")) {
            if (part.isEmpty() || part == ".") {
                trailingSlash = true
                continue
            }
            trailingSlash = false
            if (part == "..") {
                if (out.isNotEmpty()) out.removeAt(out.size - 1)
                continue
            }
            out.add(part)
        }
        val sb = StringBuilder()
        for (part in out) sb.append('/').append(part)
        if (sb.isEmpty()) return "/"
        return if (trailingSlash) sb.append('/').toString() else sb.toString()
    }

    /** Go 的 `path.Base`：末尾斜杠不算，空路径给 "."，全斜杠给 "/" */
    fun base(p: String): String {
        if (p.isEmpty()) return "."
        var s = p
        while (s.length > 1 && s.endsWith('/')) s = s.dropLast(1)
        val i = s.lastIndexOf('/')
        if (i >= 0) s = s.substring(i + 1)
        return if (s.isEmpty()) "/" else s
    }

    /** Go 的 `path.Ext`：最后一个点到结尾，点在分隔符之前则视为无扩展名 */
    fun ext(p: String): String {
        val i = p.lastIndexOf('/')
        val dot = p.lastIndexOf('.')
        return if (dot < 0 || (i >= 0 && dot < i)) "" else p.substring(dot)
    }

    /** Go 的 `path.Dir`：去掉末段后 Clean，空路径给 "."，全斜杠给 "/" */
    fun dir(p: String): String {
        val i = p.lastIndexOf('/')
        return clean(if (i < 0) "." else p.substring(0, i + 1))
    }

    /** Go 的 `path.Join(base, name)`：`/` 与 `a` 拼成 `/a`，不会出现双斜杠 */
    fun join(base: String, name: String): String = clean("$base/$name")

    /**
     * Go 的 `filepath.Base`：末尾分隔符不算，全分隔符或空串返回 `File.separator`。
     * Windows 下 `\` 与 `/` 都算分隔符，与 `filepath` 一致（上传只取基名靠它防穿越）。
     */
    fun fileBase(filename: String): String {
        var end = filename.length
        while (end > 0 && isSeparator(filename[end - 1])) end--
        var s = filename.substring(0, end)
        val cut = maxOf(s.lastIndexOf('\\'), s.lastIndexOf('/'))
        if (cut >= 0) s = s.substring(cut + 1)
        return if (s.isEmpty()) File.separator else s
    }

    private fun isSeparator(c: Char): Boolean = c == '/' || c == '\\'

    /** `http.Error` 与 416 共用的错误实体：纯文本一行，带 `X-Content-Type-Options: nosniff` */
    fun errorBody(text: String): ByteArray = (text + "\n").toByteArray(Charsets.UTF_8)

    /** 供调用方计算多区间响应长度时复用：头部一律按 ISO-8859-1 落字节 */
    fun bytesOf(s: String): ByteArray = s.toByteArray(Charsets.ISO_8859_1)
}
