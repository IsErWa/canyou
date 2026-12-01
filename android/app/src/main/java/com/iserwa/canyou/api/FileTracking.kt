package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.share.PathUtil
import java.io.File

/**
 * 单文件下载 / 预览的记账入参，逐条对应 `internal/share/handler.go` 的
 * `fileKind`、`fileDisplayName`、`statFile`。
 *
 * 这三处的取值直接进下载记录（分类、展示名、明细），`/api/downloads` 的 JSON 是逐字节
 * 对拍的对象，因此语义必须与 PC 版一字不差。
 */

/**
 * 判定单文件传输记录分类：`preview` 预览 / `file` 下载。
 *
 * 前端用 `?cy=` 标注意图；旧链接或直连没有这个参数时按 `Range` 头兜底判为预览
 * （视频/音频拖动会发带 Range 的 GET）。
 */
fun fileKind(request: HttpRequest): String {
    when (request.queryParam("cy")) {
        "preview" -> return "preview"
        "download" -> return "file"
    }
    if (!request.header("range").isNullOrEmpty()) return "preview"
    return "file"
}

/** 取 URL 路径末段作为展示名；根路径或空值回退为「文件」 */
fun fileDisplayName(urlPath: String): String {
    val name = PathUtil.base(PathUtil.clean("/$urlPath"))
    if (name.isEmpty() || name == "/" || name == ".") return "文件"
    return name
}

/**
 * 为单文件下载/预览生成一条明细（基名、大小、修改时间）；不可读或不是普通文件时返回空，
 * 前端点击详情时退回为仅有名字的展示。
 *
 * PC 版用 `os.Stat`（跟随符号链接）再看 `IsDir`，这里用 `File.isFile` 是同一判据。
 */
fun statFile(viewDir: File, urlPath: String): List<TransferFile> {
    val name = PathUtil.clean("/$urlPath")
    val full = if (name == "/") viewDir else File(viewDir, name.removePrefix("/"))
    if (!full.isFile) return emptyList()
    return listOf(
        TransferFile(
            name = PathUtil.base(name),
            size = full.length(),
            modified = GoTime.rfc3339Nano(full.lastModified()),
        ),
    )
}
