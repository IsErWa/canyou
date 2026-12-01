package com.iserwa.canyou.ws

/**
 * RFC6455 的帧类型与关闭码。
 *
 * 判定细节（错误文本、1002/1009 的触发顺序、close 回声规则）必须照抄 gorilla v1.5.3，
 * 因为 PC 版用的就是它，差异会表现成「PC 能忍、安卓断线」。完整清单见 STATUS.md K-20。
 */
internal object WsProtocol {

    // 帧类型
    const val OP_CONTINUATION = 0x0
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA

    // 关闭码
    const val CLOSE_NORMAL = 1000
    const val CLOSE_PROTOCOL = 1002
    const val CLOSE_NO_STATUS = 1005
    const val CLOSE_TOO_BIG = 1009

    /** `internal/chat/chat.go` 的 `CloseTryAgainLater`：服务重启/房间不可用时主动断开，前端据此重连 */
    const val CLOSE_TRY_AGAIN_LATER = 1013

    /** gorilla 的 `maxControlFramePayloadSize`：控制帧载荷上限，也是协议错误说明文本的截断长度 */
    const val MAX_CONTROL_PAYLOAD = 125

    /** `chat.go` 的 `SetReadLimit(16 * 1024)`：单条消息累计上限，超限回 1009 */
    const val READ_LIMIT = 16 * 1024
}
