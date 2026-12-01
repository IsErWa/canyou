package com.iserwa.canyou.store

/**
 * A2-13：聊天记录的 SQLite 实现，语义逐条对齐 `internal/storage/messages.go`（bbolt 版）。
 *
 * 与旧版纯 SQLite 实现的区别（PC 已迁到 bbolt，这里以当前代码为准）：
 * - 多了「每设备视图」：`chat_state`（可见条数、已读水位线）与 `chat_hidden`
 *   （本设备隐藏的 tombstone）；
 * - 主表裁剪仍只在追加/改保留条数时发生，并且与写入同事务；
 * - `deleteOwn` 删主表行并清掉**所有设备**指向它的 tombstone。
 *
 * 两张新表用 `CREATE TABLE IF NOT EXISTS` 在构造时补齐：它们不占 `user_version`，
 * 老库打开即自动获得，与 `allowed_devices` 的「按需补列」同一种演进方式。
 *
 * 语句都做成常量，`tools/probe/kotlin-sqlcheck` 的录制会话按原文覆盖、再由真 SQLite 复放。
 */
class SqliteMessageStore(private val session: SqlSession) : MessageStore {

    init {
        session.transaction {
            session.exec(CREATE_STATE)
            session.exec(CREATE_HIDDEN)
        }
    }

    override fun snapshotFor(clientId: String): Pair<List<ChatMessage>, ChatState> = session.transaction {
        var visibleLimit = ChatLimits.DEFAULT_VISIBLE
        var lastRead = 0L
        session.query(READ_STATE, listOf(clientId), 2).firstOrNull()?.let { row ->
            val limit = row[0]?.toIntOrNull()
            if (limit != null && limit in 1..ChatLimits.MAX_LIMIT) visibleLimit = limit
            lastRead = row[1]?.toLongOrNull() ?: 0L
        }
        val hidden = session.query(READ_HIDDEN, listOf(clientId)).mapNotNull { it[0]?.toLong() }.toHashSet()
        val numbers = HashMap<String, Long>()
        val colors = HashMap<String, Int>()
        for (row in session.query(READ_DEVICE_META, emptyList(), 3)) {
            val did = row[0] ?: continue
            numbers[did] = row[1]?.toLongOrNull() ?: 0L
            colors[did] = row[2]?.toIntOrNull() ?: 0
        }
        val messages = ArrayList<ChatMessage>()
        for (row in session.query(READ_MESSAGES, emptyList(), 6)) {
            val id = row[0]?.toLongOrNull() ?: continue
            if (id in hidden) continue
            val client = row[1] ?: ""
            messages.add(
                ChatMessage(
                    id = id,
                    clientId = client,
                    no = numbers[client] ?: 0L,
                    color = colors[client] ?: -1,
                    name = row[2] ?: "",
                    ip = row[3] ?: "",
                    time = row[4] ?: "",
                    text = row[5] ?: "",
                ),
            )
        }
        val start = if (messages.size > visibleLimit) messages.size - visibleLimit else 0
        val view = messages.subList(start, messages.size).toList()
        val unread = view.count { it.id > lastRead }
        view to ChatState(visibleLimit = visibleLimit, lastRead = lastRead, unread = unread)
    }

    override fun append(message: ChatMessage): Pair<ChatMessage, Int> = session.transaction {
        val limit = retention()
        session.exec(INSERT_MESSAGE, listOf(message.clientId, message.name, message.ip, message.time, message.text))
        val id = session.query(LAST_INSERT_ID).firstOrNull()?.get(0)?.toLongOrNull()
            ?: throw IllegalStateException("无法读取消息编号")
        session.exec(PRUNE, listOf(limit.toString()))
        message.copy(id = id) to limit
    }

    override fun hide(clientId: String, ids: List<Long>): List<Long> {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        return session.transaction {
            val out = ArrayList<Long>()
            for (id in ids.distinct()) {
                if (id <= 0) continue
                // 主表已淘汰或从未存在的 id 静默跳过
                if (session.query(EXISTS_MESSAGE, listOf(id.toString())).isEmpty()) continue
                if (session.query(EXISTS_HIDDEN, listOf(clientId, id.toString())).isNotEmpty()) continue
                session.exec(INSERT_HIDDEN, listOf(clientId, id.toString()))
                out.add(id)
            }
            gcTombstones(clientId)
            out.sort()
            out
        }
    }

    override fun deleteOwn(clientId: String, ids: List<Long>): List<Long> {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        return session.transaction {
            val out = ArrayList<Long>()
            for (id in ids.distinct()) {
                if (id <= 0) continue
                val owner = session.query(MESSAGE_OWNER, listOf(id.toString())).firstOrNull()?.get(0) ?: continue
                if (owner != clientId) continue // 非本机消息，忽略
                session.exec(DELETE_MESSAGE, listOf(id.toString()))
                session.exec(DELETE_HIDDEN_ANY, listOf(id.toString()))
                out.add(id)
            }
            out.sort()
            out
        }
    }

    override fun setLastRead(clientId: String, id: Long) {
        if (clientId.isEmpty() || id <= 0) return
        session.transaction {
            session.exec(ENSURE_STATE, listOf(clientId))
            // 只增不减：条件更新比「读-比较-写」少一次竞态窗口
            session.exec(ADVANCE_READ, listOf(id.toString(), clientId, id.toString()))
        }
    }

    override fun setVisibleLimit(clientId: String, limit: Int) {
        if (clientId.isEmpty()) throw IllegalStateException("缺少设备标识")
        if (limit < 1 || limit > ChatLimits.MAX_LIMIT) throw IllegalStateException("可见条数必须为 1–10000 的整数")
        session.transaction {
            session.exec(ENSURE_STATE, listOf(clientId))
            session.exec(SET_VISIBLE, listOf(limit.toString(), clientId))
            gcTombstones(clientId)
        }
    }

    override fun globalLimit(): Int = session.transaction { retention() }

    override fun setLimit(limit: Int): Long {
        if (limit < 1 || limit > ChatLimits.MAX_LIMIT) throw IllegalStateException("保留条数必须为 1–10000 的整数")
        return session.transaction {
            session.exec(SET_RETENTION, listOf(limit.toString()))
            session.exec(PRUNE, listOf(limit.toString()))
            session.query(MIN_LIVE).firstOrNull()?.get(0)?.toLongOrNull() ?: 0L
        }
    }

    override fun close() = Unit // 连接归 [LocalStore] 所有，这里不关

    private fun retention(): Int =
        session.query(READ_RETENTION).firstOrNull()?.get(0)?.toIntOrNull()
            ?: throw IllegalStateException(SqliteSchema.RETENTION_CORRUPT)

    /** 回收「指向已被主表淘汰的消息」的 tombstone；空表时子查询为 0，一条也不会误删 */
    private fun gcTombstones(clientId: String) {
        session.exec(GC_HIDDEN, listOf(clientId))
    }

    companion object {
        const val CREATE_STATE = """CREATE TABLE IF NOT EXISTS chat_state (
 did TEXT PRIMARY KEY,
 visible_limit INTEGER NOT NULL DEFAULT 200,
 last_read INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID"""

        const val CREATE_HIDDEN = """CREATE TABLE IF NOT EXISTS chat_hidden (
 did TEXT NOT NULL,
 msg_id INTEGER NOT NULL,
 PRIMARY KEY (did, msg_id)
) WITHOUT ROWID"""

        const val READ_STATE = "SELECT visible_limit, last_read FROM chat_state WHERE did=?"
        const val READ_HIDDEN = "SELECT msg_id FROM chat_hidden WHERE did=?"
        const val READ_MESSAGES = "SELECT id, client_id, name, ip, sent_at, body FROM messages ORDER BY id"
        const val READ_DEVICE_META = "SELECT did, id, color FROM allowed_devices"
        const val INSERT_MESSAGE = "INSERT INTO messages(client_id, name, ip, sent_at, body) VALUES(?,?,?,?,?)"
        const val LAST_INSERT_ID = "SELECT last_insert_rowid()"
        const val READ_RETENTION = "SELECT retention FROM settings WHERE id=1"
        const val PRUNE = "DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY id DESC LIMIT ?)"
        const val SET_RETENTION = "UPDATE settings SET retention=? WHERE id=1"
        const val EXISTS_MESSAGE = "SELECT 1 FROM messages WHERE id=?"
        const val EXISTS_HIDDEN = "SELECT 1 FROM chat_hidden WHERE did=? AND msg_id=?"
        const val INSERT_HIDDEN = "INSERT INTO chat_hidden(did, msg_id) VALUES(?,?)"
        const val GC_HIDDEN =
            "DELETE FROM chat_hidden WHERE did=? AND msg_id < (SELECT COALESCE(MIN(id),0) FROM messages)"
        const val MIN_LIVE = "SELECT COALESCE(MIN(id),0) FROM messages"
        const val MESSAGE_OWNER = "SELECT client_id FROM messages WHERE id=?"
        const val DELETE_MESSAGE = "DELETE FROM messages WHERE id=?"
        const val DELETE_HIDDEN_ANY = "DELETE FROM chat_hidden WHERE msg_id=?"
        const val ENSURE_STATE = "INSERT OR IGNORE INTO chat_state(did, visible_limit, last_read) VALUES(?, 200, 0)"
        const val ADVANCE_READ = "UPDATE chat_state SET last_read=? WHERE did=? AND last_read<?"
        const val SET_VISIBLE = "UPDATE chat_state SET visible_limit=? WHERE did=?"
    }
}
