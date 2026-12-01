package com.iserwa.canyou.store

/**
 * 设备名单的一条记录，对应 `storage.deviceRec`（落库形态见 A2-10 的 `allowed_devices`）。
 *
 * `id` 是 SQLite 的 `INTEGER PRIMARY KEY`（bbolt 版是桶序列），聊天用它标注设备序号；
 * `color` 是头像底色索引 0..7，-1 表示未分配。
 */
data class DeviceRecord(
    val id: Long,
    val name: String,
    val theme: String,
    val color: Int,
    val authorizedAt: String,
)

/**
 * 门禁名单的读写口径，逐条对应 `internal/storage/devices.go`。
 *
 * 抽成接口是为了让 `GateApi` 能在桌面 JVM 上跑对拍（K-36 同一条路子）：生产用
 * [SqliteDeviceStore]，探针用 [MemoryDeviceStore]。
 */
interface DeviceRepository {

    /** 已登记设备指纹；按字节序返回（与 bbolt 游标一致） */
    fun allowedIds(): List<String>

    /** 仅新增未登记的设备，不覆盖已存在的名称、主题、底色或授权时间 */
    fun register(did: String, name: String, color: Int, authorizedAt: String)

    /** 读取完整资料；未登记返回 null（对应 Go 的 `ErrNotFound`） */
    fun info(did: String): DeviceRecord?

    /** 只更新既有设备的主题；未登记返回 false，**不补建**（`/gate/theme` 的语义） */
    fun setTheme(did: String, theme: String): Boolean

    /** 改名时同步权威设备名；命中只改 name、未命中则补登记（`color` 记 -1） */
    fun upsertName(did: String, name: String, authorizedAt: String)

    /** 手动选色：命中只改 color、未命中补登记 */
    fun upsertColor(did: String, name: String, color: Int, authorizedAt: String)

    /** 从名单移除；未登记返回 false */
    fun delete(did: String): Boolean
}
