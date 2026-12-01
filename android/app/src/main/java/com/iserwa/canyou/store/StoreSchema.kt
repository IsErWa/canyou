package com.iserwa.canyou.store

/**
 * 本地库文件的位置约定；建表、迁移与版本拦截都在 [SqliteSchema]（A2-10）。
 *
 * PC 版现在用的 `chat.bbolt` 无法在 JVM 上打开，安卓侧一律新建 SQLite 库，不尝试兼容 bbolt 文件。
 */
internal object StoreSchema {

    /** 库文件名，落在 App 私有目录下（PC 侧是 `%LOCALAPPDATA%\Programs\Canyou\`） */
    const val DB_FILE_NAME = "chat.db"
}
