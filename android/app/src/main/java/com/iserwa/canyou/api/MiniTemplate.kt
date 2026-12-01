package com.iserwa.canyou.api

/**
 * A2-16：`html/template` 与 `text/template` 的**极小子集**。
 *
 * 只认 `files.html`、`gate.html` 与两个 partial 用到的那几条语法，多一条都不支持 ——
 * 遇到不认识的动作用**报错**收场，而不是悄悄跳过（漏渲染一段 UI 比整页失败更难查）：
 *
 * - `{{define "名字"}}…{{end}}`（只能出现在文件顶层）
 * - `{{template "名字"}}`、`{{template "名字" .}}`（本套模板里没有别的数据源）
 * - `{{if .字段}}…{{end}}`（只判布尔字段）
 * - `{{.字段}}`
 * - `{{style "文件名"}}`、`{{script "文件名"}}`（只认白名单里的名字）
 *
 * 与 Go 的两处口径必须保持一致（K-1）：
 * 1. **CSS/JS 是内联注入的**，不是 `<link>`/`<script src>`；顺序即 [WebAssetLists] 的顺序；
 * 2. `files.html` 走 `html/template` 的转义语义，`gate.html` 走 `text/template` 的原文语义
 *    （后者的动态值由调用方先转义好，见 [IndexRenderer]）。
 */
class MiniTemplate private constructor(
    private val templates: Map<String, List<Node>>,
    private val styles: Map<String, String>,
    private val scripts: Map<String, String>,
    /** true = `html/template`（字段值按 HTML 转义），false = `text/template`（原样输出） */
    private val escapeHtml: Boolean,
) {

    /** 渲染名为 [entry] 的模板；模板或动作不认识时抛 [IllegalStateException] */
    fun render(entry: String, data: TemplateData): String {
        val nodes = templates[entry] ?: throw IllegalStateException("模板不存在: $entry")
        val out = StringBuilder(64 * 1024)
        renderNodes(nodes, data, out)
        return out.toString()
    }

    private fun renderNodes(nodes: List<Node>, data: TemplateData, out: StringBuilder) {
        for (node in nodes) {
            when (node) {
                is Node.Text -> out.append(node.text)
                is Node.Field -> {
                    val value = data.text(node.name)
                    out.append(if (escapeHtml) htmlEscape(value) else value)
                }

                is Node.If -> if (data.bool(node.field)) renderNodes(node.body, data, out)
                is Node.Call -> {
                    val target = templates[node.name] ?: throw IllegalStateException("模板不存在: ${node.name}")
                    renderNodes(target, data, out)
                }

                is Node.Style -> out.append(styles[node.name] ?: throw IllegalStateException("未许可的样式资源：${node.name}"))
                is Node.Script -> out.append(scripts[node.name] ?: throw IllegalStateException("未许可的脚本资源：${node.name}"))
            }
        }
    }

    private sealed class Node {
        class Text(val text: String) : Node()
        class Field(val name: String) : Node()
        class If(val field: String, val body: List<Node>) : Node()
        class Call(val name: String) : Node()
        class Style(val name: String) : Node()
        class Script(val name: String) : Node()
    }

    companion object {

        /**
         * 解析一套模板。[files] 是「路径 → 文本」按 [WebAssetLists] 的顺序给；
         * 入口名取文件名（`templates/files.html` → `files.html`），`define` 块按名字注册。
         */
        fun parse(
            files: List<Pair<String, String>>,
            styles: Map<String, String>,
            scripts: Map<String, String>,
            escapeHtml: Boolean,
        ): MiniTemplate {
            val templates = HashMap<String, List<Node>>()
            for ((path, text) in files) {
                val parser = Parser(text)
                val top = parser.parseBody(false)
                templates.putAll(parser.defines)
                templates[path.substringAfterLast('/')] = top
            }
            return MiniTemplate(templates, styles, scripts, escapeHtml)
        }

        /**
         * `htmlEscape`：`html/template` 的 `htmlReplacementTable`，文本节点与带引号属性值共用同一张表。
         *
         * **`=` 与反引号不转**（那是“不带引号的属性值”才用的 `htmlNospaceReplacementTable`，
         * 本项目模板里没有这种写法）；多转一个字符就会让整页字节对不上。
         */
        fun htmlEscape(text: String): String {
            val out = StringBuilder(text.length + 16)
            for (c in text) {
                when (c) {
                    '\u0000' -> out.append('\ufffd')
                    '"' -> out.append("&#34;")
                    '&' -> out.append("&amp;")
                    '\'' -> out.append("&#39;")
                    '+' -> out.append("&#43;")
                    '<' -> out.append("&lt;")
                    '>' -> out.append("&gt;")
                    else -> out.append(c)
                }
            }
            return out.toString()
        }

        /** `text/template.HTMLEscapeString`：注意与上一张表不同，`+`/`=`/反引号不转 */
        fun htmlEscapeText(text: String): String {
            val out = StringBuilder(text.length + 16)
            for (c in text) {
                when (c) {
                    '\u0000' -> out.append('\ufffd')
                    '"' -> out.append("&#34;")
                    '\'' -> out.append("&#39;")
                    '&' -> out.append("&amp;")
                    '<' -> out.append("&lt;")
                    '>' -> out.append("&gt;")
                    else -> out.append(c)
                }
            }
            return out.toString()
        }
    }

    /** 模板正文的递归下降解析：文本与 `{{…}}` 交替，`{{end}}` 结束当前层 */
    private class Parser(private val text: String) {

        private var pos = 0

        /** 本文件里 `{{define}}` 出来的模板 */
        val defines = HashMap<String, List<Node>>()

        fun parseBody(untilEnd: Boolean): List<Node> {
            val nodes = ArrayList<Node>()
            while (pos < text.length) {
                val open = text.indexOf("{{", pos)
                if (open < 0) {
                    nodes.add(Node.Text(text.substring(pos)))
                    pos = text.length
                    break
                }
                if (open > pos) nodes.add(Node.Text(text.substring(pos, open)))
                val close = text.indexOf("}}", open + 2)
                if (close < 0) throw IllegalStateException("模板动作未闭合: ${text.substring(open)}")
                val action = text.substring(open + 2, close).trim()
                pos = close + 2
                if (action == "end") {
                    if (!untilEnd) throw IllegalStateException("多余的 {{end}}")
                    return nodes
                }
                when {
                    action.startsWith("define") -> {
                        val name = literal(action.removePrefix("define").trim())
                        defines[name] = parseBody(true)
                    }

                    action.startsWith("if ") -> {
                        val field = fieldName(action.substring(3).trim())
                        nodes.add(Node.If(field, parseBody(true)))
                    }

                    action.startsWith("template ") -> nodes.add(Node.Call(literal(action.substring(9).trim())))
                    action.startsWith("style ") -> nodes.add(Node.Style(literal(action.substring(6).trim())))
                    action.startsWith("script ") -> nodes.add(Node.Script(literal(action.substring(7).trim())))
                    action.startsWith(".") -> nodes.add(Node.Field(action.substring(1)))
                    else -> throw IllegalStateException("不支持的模板动作: $action")
                }
            }
            if (untilEnd) throw IllegalStateException("缺少 {{end}}")
            return nodes
        }

        /** 取动作里的第一个双引号字符串；`{{template "x" .}}` 的尾随 `.` 直接忽略 */
        private fun literal(text: String): String {
            if (!text.startsWith("\"")) throw IllegalStateException("模板动作缺少字符串: $text")
            val end = text.indexOf('"', 1)
            if (end < 0) throw IllegalStateException("模板动作的字符串未闭合: $text")
            return text.substring(1, end)
        }

        private fun fieldName(text: String): String {
            if (!text.startsWith(".")) throw IllegalStateException("模板字段必须形如 .Name: $text")
            return text.substring(1)
        }
    }
}

/** 渲染数据：字段名与 Go 的结构体字段一一对应（`CanUpload`/`CanChat`/`ClientIP`/`Version`/`Next`） */
class TemplateData(private val values: Map<String, Any?>) {

    fun bool(name: String): Boolean = values[name] as? Boolean
        ?: throw IllegalStateException("模板字段缺失或类型不符: $name")

    fun text(name: String): String = when (val value = values[name]) {
        null -> throw IllegalStateException("模板字段缺失: $name")
        is String -> value
        else -> value.toString()
    }
}
