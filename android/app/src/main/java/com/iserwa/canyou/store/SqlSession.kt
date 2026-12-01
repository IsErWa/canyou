package com.iserwa.canyou.store

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * `android.database.sqlite.SQLiteDatabase` 用得上的最小子集。
 *
 * 为什么先抽一层：`android.database.sqlite` 只能在 Android 运行时跑，桌面 JVM 既没有它、
 * 也没有可用的 sqlite-jdbc。把语句与事务留成接口，A2-10 的建库/迁移逻辑就能用
 * 「录制会话」离线跑一遍，再由 Python 的 `sqlite3` 把同一批语句打到真库上核对结果
 * （`scripts/check-sql.ps1`）。
 *
 * 绑定参数一律是 `String?`：迁移语句不带参，下载记录桶的键用十六进制、值用 Base64，
 * 都是文本，因此不需要 `ByteArray` 绑定（`rawQuery` 本来就只收 `String[]`）。
 */
interface SqlSession {

    fun exec(sql: String, args: List<String?> = emptyList())

    /** 逐行取前 [columns] 列；SQLite 的整数在这里也按文本返回，由调用方 `toInt()` */
    fun query(sql: String, args: List<String?> = emptyList(), columns: Int = 1): List<Array<String?>>

    /** 与 `SQLiteDatabase.beginTransaction/setTransactionSuccessful/endTransaction` 同义 */
    fun <T> transaction(block: () -> T): T

    fun close()
}

/** `SQLiteDatabase` 上的真实现；`busy_timeout` 与单连接语义由 [openSqlite] 负责 */
class AndroidSqlSession(private val db: SQLiteDatabase) : SqlSession {

    override fun exec(sql: String, args: List<String?>) {
        // 模拟器实测（K-56）：`PRAGMA busy_timeout=3000` 在 SQLite 里是「会返回一行」的语句，
        // 走 execSQL 时 Android 按「不返回行」的更新语句执行，直接抛
        // "Queries can be performed using SQLiteDatabase query or rawQuery methods only"，
        // 应用一启动就崩。PRAGMA 一律走 rawQuery（游标步进一次让语句真正生效）。
        if (isPragma(sql)) {
            db.rawQuery(sql, args.toTypedArray()).use { it.moveToFirst() }
            return
        }
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.toTypedArray())
    }

    private fun isPragma(sql: String): Boolean =
        sql.trimStart().regionMatches(0, "PRAGMA", 0, 6, ignoreCase = true)

    override fun query(sql: String, args: List<String?>, columns: Int): List<Array<String?>> {
        val rows = ArrayList<Array<String?>>()
        val cursor: Cursor = db.rawQuery(sql, args.toTypedArray())
        cursor.use {
            while (it.moveToNext()) {
                val row = arrayOfNulls<String>(columns)
                for (index in 0 until columns) {
                    row[index] = if (it.isNull(index)) null else it.getString(index)
                }
                rows.add(row)
            }
        }
        return rows
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val value = block()
            db.setTransactionSuccessful()
            return value
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()
}

/**
 * 打开（必要时创建）库文件并把 `busy_timeout` 设成 PC 版同一个 3000 ms。
 *
 * PC 版是「每次操作短连接 + `SetMaxOpenConns(1)`」，安卓侧反过来只保留一条长连接：
 * 同一时刻只有一个写者，`busy_timeout` 只是给多线程访问留的退路，语义与 PC 一致。
 */
fun openSqlite(file: File): AndroidSqlSession {
    file.parentFile?.mkdirs()
    val db = SQLiteDatabase.openOrCreateDatabase(file, null)
    val session = AndroidSqlSession(db)
    // 与 internal/storage 的 PRAGMA busy_timeout=3000 一致（单位毫秒）
    session.exec("PRAGMA busy_timeout=${SqliteSchema.BUSY_TIMEOUT_MS}")
    return session
}
