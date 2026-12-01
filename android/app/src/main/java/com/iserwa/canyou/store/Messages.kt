package com.iserwa.canyou.store

/**
 * 聊天主表的一条消息，字段与顺序照 `storage.Message`（`internal/storage/messages.go`）。
 *
 * `no` 与 `color` 是发送方在门禁名单里的主键编号与预设底色，**读取时**从
 * `allowed_devices` 映射填充，不落库；无资料时保持 0 / -1。
 */
data class ChatMessage(
    val id: Long,
    val clientId: String,
    val no: Long,
    val color: Int,
    val name: String,
    val ip: String,
    val time: String,
    val text: String,
)

/** 某设备对聊天主表的本地视图状态，字段照 `storage.ChatState` */
data class ChatState(
    val visibleLimit: Int,
    val lastRead: Long,
    val unread: Int,
)

/**
 * 聊天记录的读写口径，逐条对应 `internal/storage/messages.go`（bbolt 版）。
 *
 * 抽成接口的理由与 [DeviceRepository] 相同（K-36）：生产用 [SqliteMessageStore]，
 * 探针用 [MemoryMessageStore]，两端跑同一批步骤才能逐行比对。
 *
 * 失败一律抛异常，消息文本与 Go 的 `errors.New(...)` 保持一致，`ChatRoom` 原样转发给前端。
 */
interface MessageStore {

    /** 本设备视角的历史：跳过本设备隐藏的 id，取最新 `visibleLimit` 条，并算出未读数 */
    fun snapshotFor(clientId: String): Pair<List<ChatMessage>, ChatState>

    /** 追加一条消息并裁剪主表；返回带自增 id 的消息与当前全局保留条数 */
    fun append(message: ChatMessage): Pair<ChatMessage, Int>

    /** 本设备隐藏指定 id（不校验归属），返回实际隐藏的 id（去重升序） */
    fun hide(clientId: String, ids: List<Long>): List<Long>

    /** 从主表删除**本人**消息并广播用；返回实际删除的 id（去重升序） */
    fun deleteOwn(clientId: String, ids: List<Long>): List<Long>

    /** 推进已读水位线，只增不减 */
    fun setLastRead(clientId: String, id: Long)

    /** 设置本设备可见条数（1..10000） */
    fun setVisibleLimit(clientId: String, limit: Int)

    /** 当前全局保留条数（`settings.retention`） */
    fun globalLimit(): Int

    /** 调整全局保留条数并立即裁剪；返回裁剪后最小的存活 id（空表为 0） */
    fun setLimit(limit: Int): Long

    fun close()
}

/** `internal/storage/messages.go` 的三个常量 */
object ChatLimits {
    /** 全局主表封顶与设备可见条数共用的硬上限 */
    const val MAX_LIMIT = 10000

    /** 全局主表封顶的默认值（`messages.go` 的 `defaultChatLimit`） */
    const val DEFAULT_LIMIT = 1000

    /** 单设备本机可见条数的默认值 */
    const val DEFAULT_VISIBLE = 200

    /** 房间同时在线的连接上限（`chat.go` 的 `len(r.clients) >= 64`） */
    const val MAX_CLIENTS = 64
}

/**
 * 内存版：形状照 bbolt 的桶（主表按 id 升序、每设备一个子桶存 tombstone 与标量），
 * 供桌面 JVM 探针使用。行为必须与 [SqliteMessageStore] 在每一步上等价。
 */
class MemoryMessageStore(
    initialRetention: Int = ChatLimits.DEFAULT_LIMIT,
    /** 读历史时回填发送方的设备序号与底色；为 null 时一律按未登记处理（0 / -1） */
    private val devices: DeviceRepository? = null,
) : MessageStore {

    private val messages = java.util.TreeMap<Long, ChatMessage>()
    private val hidden = HashMap<String, java.util.TreeSet<Long>>()
    private val visible = HashMap<String, Int>()
    private val lastRead = HashMap<String, Long>()
    private var retention = initialRetention

    /** 对应 bbolt 的桶序列：只增不减，删除/裁剪都不会让 id 回退 */
    private var lastID = 0L

    @Synchronized
    override fun snapshotFor(clientId: String): Pair<List<ChatMessage>, ChatState> {
        val state = ChatState(
            visibleLimit = visible[clientId] ?: ChatLimits.DEFAULT_VISIBLE,
            lastRead = lastRead[clientId] ?: 0L,
            unread = 0,
        )
        val hide = hidden[clientId] ?: emptySet<Long>()
        var list = messages.values.filter { it.id !in hide }
        if (list.size > state.visibleLimit) list = list.subList(list.size - state.visibleLimit, list.size)
        // 与 `SnapshotFor` 同序：先按设备名单回填发送方元数据，再统计未读
        list = list.map { annotate(it) }
        val unread = list.count { it.id > state.lastRead }
        return list to state.copy(unread = unread)
    }

    @Synchronized
    override fun append(message: ChatMessage): Pair<ChatMessage, Int> {
        lastID += 1
        val stored = message.copy(id = lastID)
        messages[stored.id] = stored
        prune(retention)
        return stored to retention
    }

    @Synchronized
    override fun hide(clientId: String, ids: List<Long>): List<Long> {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        val set = hidden.getOrPut(clientId) { java.util.TreeSet() }
        val out = ArrayList<Long>()
        for (id in ids.distinct().sorted()) {
            if (id <= 0) continue
            if (!messages.containsKey(id)) continue
            if (set.add(id)) out.add(id)
        }
        val minLive = minLive()
        if (minLive > 0) set.headSet(minLive).clear()
        return out
    }

    @Synchronized
    override fun deleteOwn(clientId: String, ids: List<Long>): List<Long> {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        val out = ArrayList<Long>()
        for (id in ids.distinct().sorted()) {
            if (id <= 0) continue
            val current = messages[id] ?: continue
            if (current.clientId != clientId) continue
            messages.remove(id)
            out.add(id)
            for (set in hidden.values) set.remove(id)
        }
        return out
    }

    @Synchronized
    override fun setLastRead(clientId: String, id: Long) {
        if (clientId.isEmpty() || id <= 0) return
        val current = lastRead[clientId] ?: 0L
        if (id <= current) return
        lastRead[clientId] = id
    }

    @Synchronized
    override fun setVisibleLimit(clientId: String, limit: Int) {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        if (limit < 1 || limit > ChatLimits.MAX_LIMIT) throw IllegalStateException("可见条数必须为 1–10000 的整数")
        visible[clientId] = limit
        val set = hidden[clientId] ?: return
        val minLive = minLive()
        if (minLive > 0) set.headSet(minLive).clear()
    }

    @Synchronized
    override fun globalLimit(): Int = retention

    @Synchronized
    override fun setLimit(limit: Int): Long {
        if (limit < 1 || limit > ChatLimits.MAX_LIMIT) throw IllegalStateException("保留条数必须为 1–10000 的整数")
        retention = limit
        prune(limit)
        return minLive()
    }

    @Synchronized
    override fun close() = Unit

    /**
     * 历史消息的发送方元数据：已登记取设备行的主键与底色，未登记为 0 / **-1**。
     *
     * 注意与 [ChatRoom.deviceMeta] 的 0 / 0 不是同一口径：那是 Go 握手时的
     * `DeviceMeta` 零值，这里对位 `SnapshotFor` 里 `else { messages[i].Color = -1 }`。
     */
    private fun annotate(message: ChatMessage): ChatMessage {
        val record = devices?.info(message.clientId) ?: return message.copy(no = 0L, color = -1)
        return message.copy(no = record.id, color = record.color)
    }

    /** 主表最小存活 id；空表为 0（对应 bbolt 的 `readMinLive`） */
    private fun minLive(): Long = if (messages.isEmpty()) 0L else messages.firstKey()

    private fun prune(limit: Int) {
        while (messages.size > limit) messages.pollFirstEntry()
    }
}
