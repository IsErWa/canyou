package com.iserwa.canyou.store

/**
 * [DeviceRepository] 的内存实现，只给探针用（生产一律 [SqliteDeviceStore]）。
 *
 * 语义逐条对齐 SQLite 版：`register` 不覆盖、`setTheme` 不补建、`upsert*` 命中只改目标列、
 * `delete` 未登记返回 false。`id` 从 1 开始递增（对应 `INTEGER PRIMARY KEY`）。
 */
class MemoryDeviceStore : DeviceRepository {

    private val rows = java.util.TreeMap<String, DeviceRecord>()
    private var sequence = 0L

    override fun allowedIds(): List<String> = rows.keys.toList()

    override fun register(did: String, name: String, color: Int, authorizedAt: String) {
        if (rows.containsKey(did)) return
        rows[did] = DeviceRecord(++sequence, name, "system", color, authorizedAt)
    }

    override fun info(did: String): DeviceRecord? = rows[did]

    override fun setTheme(did: String, theme: String): Boolean {
        val record = rows[did] ?: return false
        rows[did] = record.copy(theme = theme)
        return true
    }

    override fun upsertName(did: String, name: String, authorizedAt: String) {
        val record = rows[did]
        rows[did] = if (record == null) {
            DeviceRecord(++sequence, name, "system", -1, authorizedAt)
        } else {
            record.copy(name = name)
        }
    }

    override fun upsertColor(did: String, name: String, color: Int, authorizedAt: String) {
        val record = rows[did]
        rows[did] = if (record == null) {
            DeviceRecord(++sequence, name, "system", color, authorizedAt)
        } else {
            record.copy(color = color)
        }
    }

    override fun delete(did: String): Boolean = rows.remove(did) != null
}
