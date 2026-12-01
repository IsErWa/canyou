package com.iserwa.canyou.app

import java.net.URI

/**
 * A3-4 第 5 条桥接的**判定部分**：哪些预览链接要交给系统浏览器（Custom Tabs），哪些留在 WebView。
 *
 * 前端 `files.js` 的 `kindOf` 把文件分成 image/video/audio/blank 四类，只有 `blank`
 * （PDF/HTML/文本与代码）会 `target=_blank`。WebView 不能渲染 PDF，HTML/文本又会被当成页面执行，
 * 所以这一类交给系统浏览器；图片/音视频由页面内的浮层预览，根本不走这里。
 *
 * 判定顺序与 `kindOf` 完全一致：先 image、再 video、再 audio、最后 blank。
 */
object PreviewRouting {

    private val IMAGE = Regex("\\.(png|jpe?g|gif|webp|bmp|ico|avif|svg)$", RegexOption.IGNORE_CASE)
    private val VIDEO = Regex("\\.(mp4|webm)$", RegexOption.IGNORE_CASE)
    private val AUDIO = Regex("\\.(mp3|wav|ogg|oga|flac|m4a|aac)$", RegexOption.IGNORE_CASE)
    private val BLANK = Regex(
        "\\.(pdf|html?|txt|log|md|csv|json|xml|ya?ml|ini|conf|cnf|toml|properties" +
            "|sql|sh|bat|ps1|py|jsx?|tsx?|go|cpp|hpp|c|h|java|rs|rb|php|css|vue|swift|kt|lua)$",
        RegexOption.IGNORE_CASE,
    )

    /** 与 `files.js` 的 `kindOf` 同名同序，返回空串表示普通下载 */
    fun kindOf(name: String): String = when {
        IMAGE.containsMatchIn(name) -> "image"
        VIDEO.containsMatchIn(name) -> "video"
        AUDIO.containsMatchIn(name) -> "audio"
        BLANK.containsMatchIn(name) -> "blank"
        else -> ""
    }

    /**
     * 该 URL 是否属于「新标签页预览」：取路径最后一段（去掉查询与片段）判 [kindOf]。
     * URL 里带 `?did=…&cy=preview`，扩展名只看路径部分。
     */
    fun opensInBrowser(url: String): Boolean {
        val path = try {
            URI.create(url).path ?: return false
        } catch (e: IllegalArgumentException) {
            return false
        }
        val name = path.substringAfterLast('/')
        if (name.isEmpty()) return false
        return kindOf(name) == "blank"
    }

    /** 只认本机服务：`127.0.0.1` / `localhost` 的任意端口 */
    fun isLocalService(url: String): Boolean {
        val host = try {
            URI.create(url).host ?: return false
        } catch (e: IllegalArgumentException) {
            return false
        }
        return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }
}
