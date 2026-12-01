package com.iserwa.canyou.store

/**
 * A2-10：建库与迁移，逐条照 `git show 9b79629^:internal/storage/{sqlite,messages,devices}.go`。
 *
 * 三张表各归各的历史：
 * - `messages` + `settings`：聊天库，占 `user_version`，迁移闸门是「版本比我新就拒绝」；
 * - `allowed_devices`：门禁名单，历史上每次操作短连接建表，**不占** `user_version`，
 *   只用 `pragma_table_info` 逐列补齐（`id` 主键替代旧的 `did` 主键、`color`、`theme`）；
 * - `download_kv` + `download_seq`：安卓新增（PC 现在是 bbolt，没有 SQL 历史包袱），
 *   把 [DownloadStore] 依赖的「有序 KV + Sequence」原样落成表，键用十六进制文本，
 *   保证 `ORDER BY key` 与 bbolt 的无符号字节序一致（K-36）。
 *
 * 语句拆成一条一条执行：`SQLiteDatabase.execSQL` 与 `sqlite3` CLI 对多语句批处理的支持
 * 不一致（前者在部分版本只跑第一条），拆开后离线复放也更好核对。
 */
object SqliteSchema {

    /** 与 PC 版 `PRAGMA busy_timeout=3000` 一致 */
    const val BUSY_TIMEOUT_MS = 3000

    /** 聊天库版本，照旧 Go 实现的 `user_version=1`；比它新就拒绝打开 */
    const val CHAT_VERSION = 1

    /** `settings.retention` 的初始值与上限；默认值跟 `messages.go` 的 `defaultChatLimit`（旧 sqlite 实现是 200） */
    const val DEFAULT_RETENTION = 1000
    const val MAX_RETENTION = 10000

    const val NEWER_DB = "数据库版本较新，请使用新版 Canyou"
    const val RETENTION_CORRUPT = "聊天记录保留设置损坏"

    const val CREATE_MESSAGES = """CREATE TABLE messages (
 id INTEGER PRIMARY KEY AUTOINCREMENT,
 client_id TEXT NOT NULL, name TEXT NOT NULL, ip TEXT NOT NULL,
 sent_at TEXT NOT NULL, body TEXT NOT NULL
)"""

    const val CREATE_SETTINGS =
        "CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id=1), retention INTEGER NOT NULL CHECK(retention BETWEEN 1 AND 10000))"

    const val INSERT_SETTINGS = "INSERT INTO settings(id,retention) VALUES(1,$DEFAULT_RETENTION)"

    const val CREATE_DEVICES = """CREATE TABLE IF NOT EXISTS allowed_devices (
 id INTEGER PRIMARY KEY AUTOINCREMENT,
 did TEXT NOT NULL UNIQUE,
 name TEXT NOT NULL DEFAULT '',
 authorized_at TEXT NOT NULL
)"""

    const val RENAME_DEVICES_LEGACY = "ALTER TABLE allowed_devices RENAME TO allowed_devices_legacy"

    /** 旧版表是 `did` 作主键、没有 `id` 列；重建后把存量设备原样搬过去 */
    const val CREATE_DEVICES_NEW = """CREATE TABLE allowed_devices (
 id INTEGER PRIMARY KEY AUTOINCREMENT,
 did TEXT NOT NULL UNIQUE,
 name TEXT NOT NULL DEFAULT '',
 authorized_at TEXT NOT NULL
)"""

    const val COPY_DEVICES_LEGACY =
        "INSERT INTO allowed_devices(did, name, authorized_at) SELECT did, '', authorized_at FROM allowed_devices_legacy"

    const val DROP_DEVICES_LEGACY = "DROP TABLE allowed_devices_legacy"

    const val ADD_DEVICE_COLOR = "ALTER TABLE allowed_devices ADD COLUMN color INTEGER NOT NULL DEFAULT -1"

    const val ADD_DEVICE_THEME =
        "ALTER TABLE allowed_devices ADD COLUMN theme TEXT NOT NULL DEFAULT 'system' CHECK(theme IN ('dark','light','system'))"

    /** 下载记录的有序键值表；十六进制键 + `WITHOUT ROWID` 才有「按字节序」的 `ORDER BY key` */
    const val CREATE_DOWNLOAD_KV = """CREATE TABLE IF NOT EXISTS download_kv (
 did TEXT NOT NULL,
 key TEXT NOT NULL,
 value TEXT NOT NULL,
 PRIMARY KEY(did, key)
) WITHOUT ROWID"""

    /** 等价 bbolt 的 `NextSequence`：每设备一个自增号，删除记录不回退 */
    const val CREATE_DOWNLOAD_SEQ = """CREATE TABLE IF NOT EXISTS download_seq (
 did TEXT PRIMARY KEY,
 value INTEGER NOT NULL
) WITHOUT ROWID"""

    /** 与 Go 的 `DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY id DESC LIMIT ?)` 同义 */
    fun pruneSql(limit: Int): String =
        "DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY id DESC LIMIT $limit)"

    /** 打开时调用一次：建表、迁移、按保留条数裁剪；任何一步失败都直接抛出，不虚报成功 */
    fun initialize(session: SqlSession) {
        session.exec("PRAGMA busy_timeout=$BUSY_TIMEOUT_MS")
        val version = session.query("PRAGMA user_version").firstOrNull()?.get(0)?.toIntOrNull() ?: 0
        if (version > CHAT_VERSION) throw IllegalStateException(NEWER_DB)
        session.transaction {
            if (version == 0) {
                session.exec(CREATE_MESSAGES)
                session.exec(CREATE_SETTINGS)
                session.exec(INSERT_SETTINGS)
                session.exec("PRAGMA user_version=$CHAT_VERSION")
            }
            val limit = session.query("SELECT retention FROM settings WHERE id=1")
                .firstOrNull()?.get(0)?.toIntOrNull()
                ?: throw IllegalStateException(RETENTION_CORRUPT)
            if (limit < 1 || limit > MAX_RETENTION) throw IllegalStateException(RETENTION_CORRUPT)
            session.exec(pruneSql(limit))
        }
        session.transaction { ensureDevices(session) }
        session.transaction {
            session.exec(CREATE_DOWNLOAD_KV)
            session.exec(CREATE_DOWNLOAD_SEQ)
        }
    }

    /** 门禁名单的逐列迁移；顺序与 Go 一致：建表 → 补 `id` 主键 → `color` → `theme` */
    private fun ensureDevices(session: SqlSession) {
        session.exec(CREATE_DEVICES)
        if (columnCount(session, "allowed_devices", "id") == 0) {
            session.exec(RENAME_DEVICES_LEGACY)
            session.exec(CREATE_DEVICES_NEW)
            session.exec(COPY_DEVICES_LEGACY)
            session.exec(DROP_DEVICES_LEGACY)
        }
        if (columnCount(session, "allowed_devices", "color") == 0) session.exec(ADD_DEVICE_COLOR)
        if (columnCount(session, "allowed_devices", "theme") == 0) session.exec(ADD_DEVICE_THEME)
    }

    private fun columnCount(session: SqlSession, table: String, column: String): Int =
        session.query("SELECT COUNT(*) FROM pragma_table_info('$table') WHERE name='$column'")
            .firstOrNull()?.get(0)?.toIntOrNull() ?: 0
}
