package com.iserwa.canyou.store

/**
 * [DeviceRepository] 的 SQLite 实现，语句照 `git show 9b79629^:internal/storage/devices.go`。
 *
 * 表结构由 A2-10 建好（`id` 自增主键、`did` UNIQUE、`name`/`authorized_at`、`color` 默认 -1、
 * `theme` 默认 system）。这里只做读写，不回填默认值 —— 默认值由 DDL 负责，
 * 写入端显式给值的地方（`register`/`upsertColor`）与 Go 一致。
 */
class SqliteDeviceStore(private val session: SqlSession) : DeviceRepository {

    override fun allowedIds(): List<String> =
        session.query(ALLOWED_IDS).mapNotNull { it[0] }

    override fun register(did: String, name: String, color: Int, authorizedAt: String) {
        session.exec(REGISTER, listOf(did, name, authorizedAt, color.toString()))
    }

    override fun info(did: String): DeviceRecord? {
        val row = session.query(INFO, listOf(did), 5).firstOrNull() ?: return null
        return DeviceRecord(
            id = row[0]?.toLongOrNull() ?: 0L,
            name = row[1] ?: "",
            theme = row[2] ?: "",
            color = row[3]?.toIntOrNull() ?: -1,
            authorizedAt = row[4] ?: "",
        )
    }

    override fun setTheme(did: String, theme: String): Boolean {
        session.exec(SET_THEME, listOf(theme, did))
        return changed() == 1
    }

    override fun upsertName(did: String, name: String, authorizedAt: String) {
        session.exec(UPSERT_NAME, listOf(did, name, authorizedAt))
    }

    override fun upsertColor(did: String, name: String, color: Int, authorizedAt: String) {
        session.exec(UPSERT_COLOR, listOf(did, name, authorizedAt, color.toString()))
    }

    override fun delete(did: String): Boolean {
        if (info(did) == null) return false
        session.exec(DELETE, listOf(did))
        return true
    }

    /** `RowsAffected` 的等价物：同一条连接上的 `changes()` 就是上一条写语句的命中行数 */
    private fun changed(): Int = session.query("SELECT changes()").firstOrNull()?.get(0)?.toIntOrNull() ?: 0

    companion object {
        const val ALLOWED_IDS = "SELECT did FROM allowed_devices ORDER BY did"
        const val REGISTER =
            "INSERT OR IGNORE INTO allowed_devices(did, name, authorized_at, color) VALUES(?, ?, ?, ?)"
        const val INFO = "SELECT id, name, theme, color, authorized_at FROM allowed_devices WHERE did=?"
        const val SET_THEME = "UPDATE allowed_devices SET theme=? WHERE did=?"
        const val UPSERT_NAME =
            "INSERT INTO allowed_devices(did, name, authorized_at) VALUES(?, ?, ?) ON CONFLICT(did) DO UPDATE SET name=excluded.name"
        const val UPSERT_COLOR =
            "INSERT INTO allowed_devices(did, name, authorized_at, color) VALUES(?, ?, ?, ?) ON CONFLICT(did) DO UPDATE SET color=excluded.color"
        const val DELETE = "DELETE FROM allowed_devices WHERE did=?"
    }
}
