package com.iserwa.canyou.chat

import com.iserwa.canyou.api.GoJsonWriter
import com.iserwa.canyou.store.ChatMessage

/** 在线设备条目，字段顺序照 `chat.chatDevice` */
data class ChatDevice(
    val clientId: String,
    val no: Long,
    val color: Int,
    val name: String,
    val ip: String,
)

/**
 * 房间事件，字段与顺序**逐一**照 `chat.chatEvent` 的结构体声明，`omitempty` 的字段为空时整键省略。
 *
 * 为什么连顺序都要照抄：`json.Marshal` 按结构体声明顺序输出，前端虽然按键取值，
 * 但 A4-2 的双端 diff 是逐字节比较，顺序不同就会报差异。
 *
 * 注意 `type` 与 `color` 没有 omitempty，任何事件都带这两个键。
 */
class ChatEvent(
    val type: String,
    val action: String = "",
    val time: String = "",
    val devices: List<ChatDevice>? = null,
    val clientId: String = "",
    val no: Long = 0,
    val color: Int = 0,
    val name: String = "",
    val ip: String = "",
    val message: ChatMessage? = null,
    val messages: List<ChatMessage>? = null,
    val ids: List<Long>? = null,
    val limit: Int = 0,
    val oldestId: Long = 0,
    val unread: Int = 0,
    val visibleLimit: Int = 0,
    val lastRead: Long = 0,
    val error: String = "",
    val requestId: String = "",
) {

    /** 与 `conn.WriteJSON(event)` 同形：UTF-8、末尾补一个 `\n` */
    fun encode(): ByteArray {
        val writer = GoJsonWriter()
        writer.beginObject()
        writer.name("type")
        writer.value(type)
        if (action.isNotEmpty()) {
            writer.name("action")
            writer.value(action)
        }
        if (time.isNotEmpty()) {
            writer.name("time")
            writer.value(time)
        }
        if (!devices.isNullOrEmpty()) {
            writer.name("devices")
            writer.beginArray()
            for (device in devices) device.writeTo(writer)
            writer.endArray()
        }
        if (clientId.isNotEmpty()) {
            writer.name("clientId")
            writer.value(clientId)
        }
        if (no != 0L) {
            writer.name("no")
            writer.value(no)
        }
        writer.name("color")
        writer.value(color.toLong())
        if (name.isNotEmpty()) {
            writer.name("name")
            writer.value(name)
        }
        if (ip.isNotEmpty()) {
            writer.name("ip")
            writer.value(ip)
        }
        if (message != null) {
            writer.name("message")
            message.writeTo(writer)
        }
        if (!messages.isNullOrEmpty()) {
            writer.name("messages")
            writer.beginArray()
            for (item in messages) item.writeTo(writer)
            writer.endArray()
        }
        if (!ids.isNullOrEmpty()) {
            writer.name("ids")
            writer.beginArray()
            for (id in ids) writer.value(id)
            writer.endArray()
        }
        if (limit != 0) {
            writer.name("limit")
            writer.value(limit.toLong())
        }
        if (oldestId != 0L) {
            writer.name("oldestId")
            writer.value(oldestId)
        }
        if (unread != 0) {
            writer.name("unread")
            writer.value(unread.toLong())
        }
        if (visibleLimit != 0) {
            writer.name("visibleLimit")
            writer.value(visibleLimit.toLong())
        }
        if (lastRead != 0L) {
            writer.name("lastRead")
            writer.value(lastRead)
        }
        if (error.isNotEmpty()) {
            writer.name("error")
            writer.value(error)
        }
        if (requestId.isNotEmpty()) {
            writer.name("requestId")
            writer.value(requestId)
        }
        writer.endObject()
        return writer.finish()
    }

    private fun ChatDevice.writeTo(writer: GoJsonWriter) {
        writer.beginObject()
        writer.name("clientId")
        writer.value(clientId)
        writer.name("no")
        writer.value(no)
        writer.name("color")
        writer.value(color.toLong())
        writer.name("name")
        writer.value(name)
        writer.name("ip")
        writer.value(ip)
        writer.endObject()
    }

    private fun ChatMessage.writeTo(writer: GoJsonWriter) {
        writer.beginObject()
        writer.name("id")
        writer.value(id)
        writer.name("clientId")
        writer.value(clientId)
        writer.name("no")
        writer.value(no)
        writer.name("color")
        writer.value(color.toLong())
        writer.name("name")
        writer.value(name)
        writer.name("ip")
        writer.value(ip)
        writer.name("time")
        writer.value(time)
        writer.name("text")
        writer.value(text)
        writer.endObject()
    }
}
