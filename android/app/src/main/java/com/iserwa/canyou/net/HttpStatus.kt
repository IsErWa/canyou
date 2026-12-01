package com.iserwa.canyou.net

/**
 * 状态行原因短语表，抄自 `net/http` 的 `StatusText`。
 *
 * 之所以要自己写：状态行是响应字节的一部分，两端必须逐字一致（见 STATUS.md K-15）。
 * 只收录本项目会写出的状态码；新增状态码时先确认 PC 版确实会写出它。
 */
internal object HttpStatus {

    fun reason(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        307 -> "Temporary Redirect"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        412 -> "Precondition Failed"
        413 -> "Request Entity Too Large"
        416 -> "Requested Range Not Satisfiable"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        503 -> "Service Unavailable"
        // Go 对未知状态码写的是 "Status Text Here"，照抄以免出现第三种文本
        else -> "Status Text Here"
    }
}
