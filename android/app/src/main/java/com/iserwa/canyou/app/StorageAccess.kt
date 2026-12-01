package com.iserwa.canyou.app

import java.io.File

/**
 * A3-6：SAF 树 URI → 真实路径。
 *
 * 因为有 `MANAGE_EXTERNAL_STORAGE`，`share` 层只认 `java.io.File`，不需要抽象成
 * `DocumentFile`；这里负责把系统目录选择器返回的 URI 还原成同一套路径。只处理
 * **外部存储提供方**（`com.android.externalstorage.documents`）：网盘/邮件附件之类
 * 的 provider 没有文件系统路径，返回 null 让界面提示换一个目录。
 *
 * 文档 ID 的形态是 `volumeId:relative/path`：
 * - `primary` → `/storage/emulated/0`
 * - SD 卡卷（`1A2B-3C4D` 或 UUID 形态）→ `/storage/<volumeId>`
 * - 其余卷（含 `home` 等受保护卷）一律拒绝，避免拿到别的应用的私有目录。
 *
 * 路径里的 `..`、绝对路径、空段全部拒绝（系统不该给出，但这是不可信输入）。
 */
object StorageAccess {

    const val AUTHORITY = "com.android.externalstorage.documents"

    const val PRIMARY_VOLUME = "primary"

    const val PRIMARY_ROOT = "/storage/emulated/0"

    private val SDCARD_VOLUME = Regex("^[A-Za-z0-9]{4}-[A-Za-z0-9]{4}$")

    private val UUID_VOLUME = Regex("^[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}$")

    /** `content://com.android.externalstorage.documents/tree/primary%3ADownload` → `/storage/emulated/0/Download` */
    fun realPathForTreeUri(uri: String): File? {
        if (!uri.startsWith("content://$AUTHORITY/")) return null
        val rest = uri.removePrefix("content://$AUTHORITY/")
        val docId = when {
            rest.startsWith("tree/") -> rest.removePrefix("tree/").substringBefore('/')
            rest.startsWith("document/") -> rest.removePrefix("document/").substringBefore('/')
            else -> return null
        }
        val decoded = percentDecode(docId) ?: return null
        return pathForDocumentId(decoded)
    }

    /** 已解码的文档 ID（`primary:Download/sub`）→ 真实路径；`primary:` 本身就是卷根 */
    fun pathForDocumentId(docId: String): File? {
        val colon = docId.indexOf(':')
        if (colon <= 0) return null
        val volume = docId.substring(0, colon)
        val relative = docId.substring(colon + 1)
        val root = volumeRoot(volume) ?: return null
        val clean = cleanRelative(relative) ?: return null
        return if (clean.isEmpty()) root else File(root, clean)
    }

    private fun volumeRoot(volume: String): File? = when {
        volume == PRIMARY_VOLUME -> File(PRIMARY_ROOT)
        SDCARD_VOLUME.matches(volume) || UUID_VOLUME.matches(volume) -> File("/storage/$volume")
        else -> null
    }

    /** 空串 = 卷根；绝对路径与含 `.`/`..`/空段的相对路径一律拒绝 */
    private fun cleanRelative(relative: String): String? {
        if (relative.isEmpty()) return ""
        if (relative.startsWith("/") || relative.contains('\\')) return null
        val parts = relative.split('/')
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == "..") return null
        }
        return parts.joinToString(File.separator)
    }

    /** URI 的百分号解码（文档 ID 里 `:` 与中文都会编码成 `%XX`）；非法转义返回 null */
    fun percentDecode(text: String): String? {
        if (!text.contains('%')) return text
        val out = java.io.ByteArrayOutputStream(text.length + 16)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%') {
                if (i + 2 >= text.length) return null
                val high = hexDigit(text[i + 1]) ?: return null
                val low = hexDigit(text[i + 2]) ?: return null
                out.write((high shl 4) or low)
                i += 3
                continue
            }
            // 未编码字符按 UTF-8 原样写回（一个 UTF-16 单元可能占多个字节）
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun hexDigit(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }
}
