package com.iserwa.canyou.store

import java.io.Closeable
import java.io.File

/**
 * A2-10：本地库的唯一入口 —— 开库 → 迁移 → 暴露各个 Store。
 *
 * 生命周期由 Phase 3 的前台服务持有：服务起来建一次、服务停止时 [close]。只保留一条连接，
 * 单写者语义由 [openSqlite] 的 `busy_timeout` 兜底，这里不再额外加锁（K-36）。
 *
 * @param dir App 私有目录（`context.filesDir`），库文件落在其下，文件名见 [StoreSchema.DB_FILE_NAME]
 */
class LocalStore(dir: File) : Closeable {

    private val session: SqlSession = openSqlite(File(dir, StoreSchema.DB_FILE_NAME))

    /** 下载记录：A2-9 的业务规则 + A2-10 的 SQLite 桶实现（[MemoryDownloadDb] 退为探针专用） */
    val downloads: DownloadStore

    /** 门禁设备名单：A2-12 的规则 + 与 Go 同形的读写语句（门禁与聊天的权威设备资料都在这里） */
    val devices: SqliteDeviceStore

    /** 聊天记录主表与每设备视图（A2-13），与 [devices] 共用同一个库文件与连接 */
    val messages: SqliteMessageStore

    init {
        // 任何一步迁移失败都直接抛出：宁可让服务起不来，也不能带着半个 schema 继续跑
        SqliteSchema.initialize(session)
        downloads = DownloadStore(SqliteDownloadDb(session))
        devices = SqliteDeviceStore(session)
        messages = SqliteMessageStore(session)
    }

    override fun close() {
        session.close()
    }
}
