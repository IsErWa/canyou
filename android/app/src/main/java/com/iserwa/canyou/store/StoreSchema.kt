package com.iserwa.canyou.store

/**
 * 本地库的基本约定，对应 `git show 9b79629^:internal/storage` 下的 Go 源码（旧 SQLite 版本，PLAN K-4）。
 * 注意：Kotlin 的块注释可嵌套，注释正文里不能出现斜杠紧跟星号的组合。
 *
 * PC 版现在用的 `chat.bbolt` 无法在 JVM 上打开，安卓侧一律新建 SQLite 库，不尝试兼容 bbolt 文件。
 * 建表 DDL 与迁移逻辑属于 A2-10，这里只固定「文件放哪、pragma 怎么设、版本怎么拦」。
 */
internal object StoreSchema {

    /** 库文件名，落在 App 私有目录下（PC 侧是 `%LOCALAPPDATA%\Programs\Canyou\`） */
    const val DB_FILE_NAME = "chat.db"

    /** 旧实现的连接级 pragma：单写者 + 3 秒忙等，避免并发写直接抛 SQLITE_BUSY */
    const val BUSY_TIMEOUT_MS = 3000

    /**
     * `PRAGMA user_version` 的拦截语义：库里的版本比代码期望的更新时，必须拒绝打开并保留原文件，
     * 不能静默降级或重建 —— 否则用户回退到旧版本会丢聊天记录。
     */
    const val USER_VERSION_KEY = "user_version"
}
