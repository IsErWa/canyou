package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.share.PathUtil

/**
 * Go 的 `http.Error`：纯文本一行 + `X-Content-Type-Options: nosniff` + 真实 `Content-Length`。
 *
 * 调用方必须保证还没写过头（这些分支都在写实体之前）。`/zip`、`/api/downloads` 的
 * 错误响应逐字节比对的正是这段输出，所以只此一份实现。
 */
internal fun httpError(response: HttpResponse, status: Int, text: String) {
    response.status = status
    response.header("Content-Type", "text/plain; charset=utf-8")
    response.header("X-Content-Type-Options", "nosniff")
    val body = PathUtil.errorBody(text)
    response.header("Content-Length", body.size.toString())
    response.write(body)
}
