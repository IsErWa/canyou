package com.iserwa.canyou.chat

import com.iserwa.canyou.api.GoTime
import com.iserwa.canyou.app.DeviceRules
import com.iserwa.canyou.store.ChatLimits
import com.iserwa.canyou.store.ChatMessage
import com.iserwa.canyou.store.DeviceRepository
import com.iserwa.canyou.store.MessageStore
import com.iserwa.canyou.ws.WsConn
import com.iserwa.canyou.ws.WsProtocol
import java.io.IOException
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import java.util.logging.Logger

/**
 * A2-13：`internal/chat/chat.go` 的房间移植。
 *
 * 并发模型与 Go 版同形：
 *   - 所有会改状态的命令（加入、离开、上行消息）都排进 [commands]，由**一条**房间线程串行处理，
 *     因此历史快照、落库与广播的事件顺序天然一致；
 *   - 每个连接有两条线程：读线程只负责把上行帧转成命令，写线程只负责按序写出事件，
 *     写队列满 64 条视为慢连接，踢掉并回 1013；
 *   - 关闭时先置 [closed]（拒收新命令），再逐个用 4001 断开，最后等两条 pump 退出。
 *
 * 与 Go 的差异只在实现手段：Go 用 `select` 等 ctx，这里用 50 ms 的轮询；语义不变。
 */
internal class ChatRoom(
    private val store: MessageStore,
    private val devices: DeviceRepository,
) {

    private sealed class Command

    private class Join(val client: ChatClient, val accepted: ArrayBlockingQueue<Boolean>) : Command()

    private class Leave(val client: ChatClient) : Command()

    private class Deliver(val client: ChatClient, val input: ChatInput) : Command()

    private val commands = LinkedBlockingQueue<Command>()

    @Volatile
    private var closed = false

    private val finished = CountDownLatch(1)

    /** 只在房间线程里读写 */
    private val clients = LinkedHashMap<ChatClient, Boolean>()
    private val departures = ArrayList<ChatDevice>()

    private val pumpLock = Object()
    private var pumpCount = 0

    private val thread = Thread({ run() }, "canyou-chat").apply { isDaemon = true }

    fun start() {
        thread.start()
    }

    /** 设备权威名（`allowed_devices.name`）；未登记为空串，与 `storage.DeviceName` 一致 */
    fun deviceName(did: String): String = devices.info(did)?.name ?: ""

    /** 设备序号与预设底色；未登记为 0 / 0，与 `storage.DeviceMeta` 一致
     * （注意不是 -1：Go 那边的 -1 默认值在赋值时被 `DeviceMeta` 的零值覆盖了，照抄线上行为） */
    fun deviceMeta(did: String): Pair<Long, Int> {
        val record = devices.info(did) ?: return 0L to 0
        return record.id to record.color
    }

    private fun submit(command: Command): Boolean {
        if (closed) return false
        commands.offer(command)
        return true
    }

    fun join(client: ChatClient): Boolean {
        val accepted = ArrayBlockingQueue<Boolean>(1)
        if (!submit(Join(client, accepted))) return false
        return accepted.take()
    }

    fun submitInput(client: ChatClient, input: ChatInput): Boolean = submit(Deliver(client, input))

    fun submitLeave(client: ChatClient): Boolean = submit(Leave(client))

    fun pumpsStarted(count: Int) {
        synchronized(pumpLock) { pumpCount += count }
    }

    fun pumpDone() {
        synchronized(pumpLock) {
            pumpCount--
            pumpLock.notifyAll()
        }
    }

    /** 关房间：拒绝新连接 → 停掉所有连接 → 等 pump 退出 → 释放库（连接归 LocalStore） */
    fun shutdown() {
        closed = true
        try {
            finished.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        store.close()
    }

    private fun run() {
        try {
            while (!closed) {
                val command = try {
                    commands.poll(POLL_MS, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    null
                } ?: continue
                when (command) {
                    is Join -> accept(command)
                    is Leave -> remove(command.client)
                    is Deliver -> if (clients.containsKey(command.client)) handle(command.client, command.input)
                }
                flushDepartures()
            }
        } finally {
            cleanUp()
            finished.countDown()
        }
    }

    private fun cleanUp() {
        // 关闭后到达的加入请求必须拿到明确的「不行」，否则调用线程会一直等
        while (true) {
            val pending = commands.poll() ?: break
            if (pending is Join) pending.accepted.offer(false)
        }
        for (client in clients.keys.toList()) {
            client.stop(WsProtocol.CLOSE_RESTART, "主程序已关闭消息")
        }
        synchronized(pumpLock) {
            val deadline = System.currentTimeMillis() + PUMP_WAIT_MS
            while (pumpCount > 0) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                try {
                    pumpLock.wait(left)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }

    private fun accept(join: Join) {
        val client = join.client
        if (clients.size >= ChatLimits.MAX_CLIENTS) {
            join.accepted.offer(false)
            return
        }
        val snapshot = try {
            store.snapshotFor(client.id)
        } catch (e: Exception) {
            LOG.log(Level.WARNING, "共享服务异常", e)
            join.accepted.offer(false)
            return
        }
        val limit = try {
            store.globalLimit()
        } catch (e: Exception) {
            LOG.log(Level.WARNING, "共享服务异常", e)
            join.accepted.offer(false)
            return
        }
        client.history = snapshot.first
        client.initialLimit = limit
        client.visibleLimit = snapshot.second.visibleLimit
        client.lastRead = snapshot.second.lastRead
        client.unread = snapshot.second.unread
        client.initialName = client.name
        client.initialColor = client.colorIndex
        clients[client] = true
        client.initialDevices = devices()
        broadcast(presence("joined", client.device()))
        join.accepted.offer(true)
    }

    private fun remove(client: ChatClient) {
        if (clients.remove(client) != null) {
            departures.add(client.device())
        }
    }

    /** 排队发布离开：广播中踢掉慢连接时不会递归广播，也不会重复通知 */
    private fun flushDepartures() {
        while (departures.isNotEmpty()) {
            val device = departures.removeAt(0)
            broadcast(presence("left", device))
        }
    }

    private fun presence(action: String, device: ChatDevice): ChatEvent = ChatEvent(
        type = "presence",
        action = action,
        clientId = device.clientId,
        no = device.no,
        color = device.color,
        name = device.name,
        ip = device.ip,
        time = GoTime.nowUtcRfc3339Nano(),
        devices = devices(),
    )

    private fun devices(): List<ChatDevice> = clients.keys.map { it.device() }.sortedWith { a, b ->
        compareUtf8(a.clientId, b.clientId)
    }

    private fun send(client: ChatClient, event: ChatEvent) {
        if (!clients.containsKey(client)) return
        if (!client.send.offer(event)) {
            remove(client)
            // 与 Go 的 `go c.stop(...)` 一致：踢连接不能在房间线程里阻塞
            Thread({ client.stop(WsProtocol.CLOSE_TRY_AGAIN_LATER, "接收消息过慢，请重新连接") }).start()
        }
    }

    private fun broadcast(event: ChatEvent) {
        for (client in clients.keys.toList()) send(client, event)
    }

    private fun handle(client: ChatClient, input: ChatInput) {
        val failure = { message: String ->
            send(client, ChatEvent(type = "error", error = message, requestId = input.requestId))
        }
        if (input.requestId.toByteArray(StandardCharsets.UTF_8).size > MAX_REQUEST_ID) {
            failure("请求标识过长")
            return
        }
        when (input.type) {
            "message" -> {
                val text = DeviceRules.trimSpace(input.text)
                val runes = text.codePointCount(0, text.length)
                if (!DeviceRules.validUtf8(text) || text.isEmpty() || runes > MAX_MESSAGE_RUNES) {
                    failure("消息必须为 1–2000 个字符，且不能全为空白")
                    return
                }
                val appended = try {
                    store.append(
                        ChatMessage(
                            id = 0,
                            clientId = client.id,
                            no = client.deviceNo,
                            color = client.colorIndex,
                            name = client.name,
                            ip = client.ip,
                            time = GoTime.nowUtcRfc3339Nano(),
                            text = text,
                        ),
                    )
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("消息保存失败，请检查主程序数据库后重试")
                    return
                }
                broadcast(
                    ChatEvent(
                        type = "message",
                        message = appended.first,
                        limit = appended.second,
                        requestId = input.requestId,
                    ),
                )
            }

            "rename" -> {
                val name = DeviceRules.trimSpace(input.name)
                if (!DeviceRules.validName(name)) {
                    failure("设备名称必须为 1–32 个字符，且不能含控制字符")
                    return
                }
                client.name = name
                broadcast(
                    ChatEvent(
                        type = "renamed",
                        clientId = client.id,
                        no = client.deviceNo,
                        color = client.colorIndex,
                        name = name,
                        devices = devices(),
                        requestId = input.requestId,
                    ),
                )
                // 改名同步写回门禁名单的权威设备名（历史消息的名字不回刷）；仅合法设备指纹时
                if (DeviceRules.validId(client.id)) {
                    try {
                        devices.upsertName(client.id, name, GoTime.nowRfc3339())
                    } catch (e: Exception) {
                        LOG.log(Level.WARNING, "共享服务异常", e)
                    }
                }
            }

            "color" -> {
                if (input.color < 0 || input.color >= DeviceRules.AVATAR_COLORS) {
                    failure("头像底色取值无效")
                    return
                }
                client.colorIndex = input.color
                broadcast(
                    ChatEvent(
                        type = "recolored",
                        clientId = client.id,
                        no = client.deviceNo,
                        color = client.colorIndex,
                        devices = devices(),
                        requestId = input.requestId,
                    ),
                )
                // 底色写回门禁名单（历史消息颜色读取时按最新值回填）；仅合法设备指纹时
                if (DeviceRules.validId(client.id)) {
                    try {
                        devices.upsertColor(client.id, client.name, input.color, GoTime.nowRfc3339())
                    } catch (e: Exception) {
                        LOG.log(Level.WARNING, "共享服务异常", e)
                    }
                }
            }

            "hide" -> {
                // 本机隐藏：不校验归属，任何人的消息都可隐藏；仅影响发起设备，不广播、不动主表
                if (input.ids.isEmpty() || input.ids.size > MAX_BATCH) {
                    failure("隐藏条数必须为 1–200 条")
                    return
                }
                val hidden = try {
                    store.hide(client.id, input.ids)
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("消息隐藏失败，请检查主程序数据库后重试")
                    return
                }
                if (hidden.isEmpty()) {
                    failure("没有找到可隐藏的消息")
                    return
                }
                send(
                    client,
                    ChatEvent(type = "hidden", ids = hidden, clientId = client.id, requestId = input.requestId),
                )
            }

            "delete" -> {
                // 删除本机消息：仅允许删除自己发出的 id，主表真删并向所有设备广播
                if (input.ids.isEmpty() || input.ids.size > MAX_BATCH) {
                    failure("删除条数必须为 1–200 条")
                    return
                }
                val deleted = try {
                    store.deleteOwn(client.id, input.ids)
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("消息删除失败，请检查主程序数据库后重试")
                    return
                }
                if (deleted.isEmpty()) {
                    failure("没有找到可删除的消息")
                    return
                }
                broadcast(
                    ChatEvent(type = "deleted", ids = deleted, clientId = client.id, requestId = input.requestId),
                )
            }

            "read" -> {
                // 上报本机已读水位线，仅持久化到该设备状态，不广播（Go 版也不回执）
                try {
                    store.setLastRead(client.id, input.lastId)
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("已读状态保存失败")
                    return
                }
                client.lastRead = input.lastId
                client.unread = 0
            }

            "visible" -> {
                // 设置本机可见条数，仅回执发起设备，不影响主表与他人
                if (input.limit < 1 || input.limit > ChatLimits.MAX_LIMIT) {
                    failure("可见条数必须为 1–10000 的整数")
                    return
                }
                try {
                    store.setVisibleLimit(client.id, input.limit)
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("可见条数保存失败，请检查主程序数据库后重试")
                    return
                }
                client.visibleLimit = input.limit
                send(
                    client,
                    ChatEvent(type = "visible", visibleLimit = input.limit, requestId = input.requestId),
                )
            }

            "retention" -> {
                if (input.limit < 1 || input.limit > ChatLimits.MAX_LIMIT) {
                    failure("保留条数必须为 1–10000 的整数")
                    return
                }
                val oldest = try {
                    store.setLimit(input.limit)
                } catch (e: Exception) {
                    LOG.log(Level.WARNING, "共享服务异常", e)
                    failure("保留数量保存失败，请检查主程序数据库后重试")
                    return
                }
                broadcast(
                    ChatEvent(
                        type = "settings",
                        limit = input.limit,
                        oldestId = oldest,
                        requestId = input.requestId,
                    ),
                )
            }

            else -> failure("无法识别的消息格式")
        }
    }

    companion object {
        private val LOG: Logger = Logger.getLogger("Canyou.chat")
        private const val POLL_MS = 50L
        private const val PUMP_WAIT_MS = 5_000L
        private const val MAX_REQUEST_ID = 64
        private const val MAX_MESSAGE_RUNES = 2000
        private const val MAX_BATCH = 200

        /** Go 的字符串比较是**字节**序；Kotlin 的 `compareTo` 比 UTF-16 单元，补充平面字符会错位 */
        private fun compareUtf8(a: String, b: String): Int {
            val left = a.toByteArray(StandardCharsets.UTF_8)
            val right = b.toByteArray(StandardCharsets.UTF_8)
            val size = minOf(left.size, right.size)
            for (i in 0 until size) {
                val diff = (left[i].toInt() and 0xFF) - (right[i].toInt() and 0xFF)
                if (diff != 0) return diff
            }
            return left.size - right.size
        }
    }
}

/**
 * 一条 WebSocket 连接对应一个客户端，字段与 `chat.chatClient` 一一对应。
 *
 * 写线程只从 [send] 取事件并按序写出，读线程只把上行帧转成命令；
 * 两条线程的退出都收敛到 [stop]（`stopOnce` 语义与 Go 的 `sync.Once` 相同）。
 */
internal class ChatClient(
    private val room: ChatRoom,
    private val conn: WsConn,
    private val socket: Socket,
    val id: String,
    @Volatile var name: String,
    val ip: String,
    val deviceNo: Long,
    @Volatile var colorIndex: Int,
) {

    val send = ArrayBlockingQueue<ChatEvent>(64)

    @Volatile
    var stopped = false
        private set

    // 下面几项由房间线程在加入时写入，写线程启动后读取
    var initialName: String = name
    var initialColor: Int = colorIndex
    var initialDevices: List<ChatDevice>? = null
    var history: List<ChatMessage> = emptyList()
    var initialLimit: Int = 0
    var visibleLimit: Int = 0
    var lastRead: Long = 0
    var unread: Int = 0

    private val stopOnce = AtomicBoolean(false)

    fun device(): ChatDevice = ChatDevice(clientId = id, no = deviceNo, color = colorIndex, name = name, ip = ip)

    /** 与 `chatClient.stop` 同序：先发关闭帧、再置停止标志、最后关套接字 */
    fun stop(code: Int, reason: String) {
        if (!stopOnce.compareAndSet(false, true)) return
        try {
            conn.writeClose(code, reason)
        } catch (e: IOException) {
            // 对端已经走了
        }
        stopped = true
        try {
            socket.close()
        } catch (e: IOException) {
            // 同上
        }
    }

    private fun write(event: ChatEvent): Boolean {
        if (stopped) return false
        return try {
            conn.writeText(String(event.encode(), StandardCharsets.UTF_8))
            true
        } catch (e: IOException) {
            false
        }
    }

    fun writePump() {
        try {
            val welcome = ChatEvent(
                type = "welcome",
                clientId = id,
                no = deviceNo,
                color = initialColor,
                name = initialName,
                ip = ip,
                limit = initialLimit,
                visibleLimit = visibleLimit,
                lastRead = lastRead,
                unread = unread,
                devices = initialDevices,
            )
            if (!write(welcome)) return
            initialDevices = null
            // 历史按 100 条一帧下发，避免单帧过大
            var start = 0
            val all = history
            while (start < all.size) {
                val end = minOf(start + HISTORY_CHUNK, all.size)
                if (!write(ChatEvent(type = "history", messages = all.subList(start, end)))) return
                start = end
            }
            history = emptyList()
            if (!write(ChatEvent(type = "ready"))) return
            var nextPing = System.currentTimeMillis() + PING_INTERVAL_MS
            while (true) {
                if (stopped) return
                val wait = nextPing - System.currentTimeMillis()
                val event = send.poll(if (wait > 0) wait else 0, TimeUnit.MILLISECONDS)
                if (event != null) {
                    if (!write(event)) return
                    continue
                }
                conn.writePing()
                nextPing = System.currentTimeMillis() + PING_INTERVAL_MS
            }
        } catch (e: IOException) {
            // 写出失败即结束
        } finally {
            stop(WsProtocol.CLOSE_NORMAL, "连接已断开")
            room.pumpDone()
        }
    }

    fun readPump() {
        try {
            while (true) {
                val message = conn.readMessage()
                val input = when {
                    message.opcode != WsProtocol.OP_TEXT -> ChatInput(type = "invalid")
                    else -> ChatInputParser.parse(message.payload) ?: ChatInput(type = "invalid")
                }
                if (!room.submitInput(this, input)) return
            }
        } catch (e: IOException) {
            // 对端断连、协议错误、读超时都在这里收尾
        } finally {
            stop(WsProtocol.CLOSE_NORMAL, "连接已断开")
            room.submitLeave(this)
            room.pumpDone()
        }
    }

    companion object {
        private const val HISTORY_CHUNK = 100
        private const val PING_INTERVAL_MS = 25_000L

        /** `chat.go` 的 `SetReadDeadline(65s)`：读超时决定连接多快被判死 */
        const val READ_DEADLINE_MS = 65_000
    }
}
