package com.iserwa.canyou.api

import java.nio.charset.StandardCharsets

/** `webui.FilesData`：页面壳只需要三个开关和客户端信息，目录内容仍由 `/api/list` 返回 */
data class FilesData(
    val canUpload: Boolean,
    val canChat: Boolean,
    val clientIP: String,
    val version: String,
)

/**
 * A2-16：`internal/webui/render.go` + `embed.go` 的移植 —— 两个页面壳的渲染。
 *
 * 三条不能改的口径：
 * 1. **CSS/JS 内联注入**：HTML 里没有 `<link>`/`<script src>`，样式与脚本的正文直接嵌进
 *    `<style>`/`<script>`；白名单与顺序照 `render.go`（`theme-bootstrap.js` 必须最先）。
 * 2. 两个模板走**不同的转义语义**：`files.html` 是 `html/template`（字段值 HTML 转义），
 *    `gate.html` 是 `text/template`（原样输出，动态值由这里先转义好）。
 * 3. 密码页的 `next` 只允许站内路径（`safeInternalTarget`），且用 `jsonString` 转成 JS 字面量，
 *    防止开放重定向与 `<script>` 截断。
 */
class IndexRenderer(assets: WebAssets) {

    private val styles: Map<String, String> = load(assets, "styles", WebAssetLists.STYLES)
    private val scripts: Map<String, String> = load(assets, "scripts", WebAssetLists.SCRIPTS)

    private val filesTemplate = MiniTemplate.parse(
        readTemplates(assets, WebAssetLists.FILES_TEMPLATES),
        styles,
        scripts,
        escapeHtml = true,
    )

    private val gateTemplate = MiniTemplate.parse(
        readTemplates(assets, WebAssetLists.GATE_TEMPLATES),
        styles,
        scripts,
        escapeHtml = false,
    )

    /** `webui.RenderFiles`：版本为空时显示 `dev` */
    fun renderFiles(data: FilesData): ByteArray {
        val fields = mapOf(
            "CanUpload" to data.canUpload,
            "CanChat" to data.canChat,
            "ClientIP" to data.clientIP,
            "Version" to displayVersion(data.version),
        )
        return filesTemplate.render("files.html", TemplateData(fields)).toByteArray(StandardCharsets.UTF_8)
    }

    /** `webui.RenderGate`：`target` 是 `r.URL.RequestURI()`，版本先按文本转义再插入 */
    fun renderGate(target: String, version: String): ByteArray {
        val fields = mapOf(
            "Next" to jsonString(safeInternalTarget(target)),
            "Version" to MiniTemplate.htmlEscapeText(displayVersion(version)),
        )
        return gateTemplate.render("gatePage", TemplateData(fields)).toByteArray(StandardCharsets.UTF_8)
    }

    companion object {

        /** `webui.displayVersion` */
        fun displayVersion(version: String): String = if (version.isEmpty()) "dev" else version

        /** `webui.safeInternalTarget`：只允许跳回本站内部路径，杜绝 `//evil.com` 之类的开放重定向 */
        fun safeInternalTarget(target: String): String {
            if (!target.startsWith("/") || target.startsWith("//")) return "/"
            for (c in "\\\"'<>` ") {
                if (target.contains(c)) return "/"
            }
            if (target.contains('\n') || target.contains('\r')) return "/"
            return target
        }

        /** `webui.jsonString`：Go 的 `json.Marshal` 已经转义 `<`，这里再兜一次底 */
        fun jsonString(value: String): String {
            val encoded = String(GoJsonWriter().apply { value(value) }.toByteArray(), StandardCharsets.UTF_8)
            return encoded.replace("<", "\\u003c")
        }

        private fun load(assets: WebAssets, dir: String, names: List<String>): Map<String, String> {
            val values = HashMap<String, String>(names.size * 2)
            for (name in names) {
                values[name] = assets.readText("$dir/$name")
                    ?: throw IllegalStateException("缺少前端资源: $dir/$name")
            }
            return values
        }

        private fun readTemplates(assets: WebAssets, paths: List<String>): List<Pair<String, String>> =
            paths.map { it to (assets.readText(it) ?: throw IllegalStateException("缺少模板: $it")) }
    }
}
