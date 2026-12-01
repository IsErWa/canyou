package com.iserwa.canyou.api

import java.io.File
import java.nio.charset.StandardCharsets

/**
 * A2-16：前端资产的来源。
 *
 * PC 版把 `internal/webui/{templates,styles,scripts}` 用 `go:embed` 编进二进制（`embed.go`），
 * 安卓侧的资源进 APK 的 assets，桌面探针则直接读源码目录 —— 三者的**内容必须是同一份**，
 * 所以渲染层只认这个接口，不关心资源从哪来。
 */
interface WebAssets {

    /** 读 `dir/name` 的 UTF-8 文本；不存在返回 null */
    fun readText(path: String): String?
}

/** 目录型来源：`root` 下就是 `templates`、`styles`、`scripts` 三个目录 */
class DirectoryAssets(private val root: File) : WebAssets {

    override fun readText(path: String): String? {
        val file = File(root, path)
        return if (file.isFile) String(file.readBytes(), StandardCharsets.UTF_8) else null
    }
}

/** 内存型来源：安卓侧把 APK assets 一次读成表传进来，探针也可以用它构造异常场景 */
class MapAssets(private val files: Map<String, String>) : WebAssets {

    override fun readText(path: String): String? = files[path]
}

/**
 * `internal/webui/render.go` 顶部的两张白名单。**顺序就是注入顺序**：
 * `theme-bootstrap.js` 必须最先（它要在样式落地前定下主题），
 * `theme.css` 必须最先（其余样式依赖其中的变量）。
 */
object WebAssetLists {

    val STYLES = listOf("theme.css", "base.css", "panels.css", "workspace.css", "gate.css")

    val SCRIPTS = listOf(
        "theme-bootstrap.js", "theme.js", "identity.js", "workspace.js", "files.js",
        "downloads.js", "upload-dialog.js", "upload.js", "chat.js", "gate.js",
    )

    /** `files.html` 的模板集合：入口 + 两个 partial（`icons.html`、`panels.html`） */
    val FILES_TEMPLATES = listOf(
        "templates/files.html",
        "templates/partials/icons.html",
        "templates/partials/panels.html",
    )

    /** `gate.html` 的模板集合：入口在 `define "gatePage"` 里，另加图标 partial */
    val GATE_TEMPLATES = listOf(
        "templates/gate.html",
        "templates/partials/icons.html",
    )
}
