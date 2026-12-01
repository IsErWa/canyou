package com.iserwa.canyou.api

/**
 * 路由表：逐条对应 `internal/server/handler.go` 与 `internal/share/handler.go`（PLAN §4 的 API 契约）。
 *
 * 这些路径同时写在前端脚本里，改任何一条都要同步改 `internal/webui/scripts`，否则两端会分叉。
 */
object ApiRoutes {
    const val INDEX = "/"
    const val FAVICON = "/favicon.ico"

    const val LIST = "/api/list"
    const val DOWNLOADS = "/api/downloads"
    const val UPLOAD = "/upload"
    const val ZIP = "/zip"

    /** WebSocket 入口，握手校验见 `internal/chat/chat.go` 与 `tools/probe/java/WsLite.java` */
    const val CHAT = "/ws/chat"

    /** 门禁相关：`internal/gate/gate.go` 以 `/gate/` 前缀拦截，未授权时统一渲染门禁页 */
    const val GATE_PREFIX = "/gate/"
    const val GATE_CHECK = "/gate/check"
    const val GATE_UNLOCK = "/gate/unlock"
    const val GATE_THEME = "/gate/theme"

    /** 下载记录接口读取设备身份时优先看这个头，其次才是 `?did=`（见 `share/download.go` 的 `didOf`） */
    const val HEADER_DEVICE_ID = "X-Device-ID"
}
