@file:Suppress("UNUSED_PARAMETER")

package android.database.sqlite

import android.database.Cursor
import java.io.File

/**
 * `android.database.sqlite.SQLiteDatabase` 的离线编译替身。
 *
 * 方法签名照 API 34 抄；`scripts/check-kotlin.ps1` 靠它在没有 Android SDK 的机器上
 * 编译 `store/SqlSession.kt`。签名一旦与真机不符，Gradle 构建会立刻报错，
 * 而不会悄悄编译通过 —— 这正是要保留替身而不是反射的原因。
 */
open class SQLiteDatabase : java.io.Closeable {

    fun execSQL(sql: String): Unit = throw UnsupportedOperationException("仅用于离线编译检查")

    fun execSQL(sql: String, bindArgs: Array<out Any?>): Unit =
        throw UnsupportedOperationException("仅用于离线编译检查")

    fun rawQuery(sql: String, selectionArgs: Array<out String?>?): Cursor =
        throw UnsupportedOperationException("仅用于离线编译检查")

    fun beginTransaction(): Unit = throw UnsupportedOperationException("仅用于离线编译检查")

    fun setTransactionSuccessful(): Unit = throw UnsupportedOperationException("仅用于离线编译检查")

    fun endTransaction(): Unit = throw UnsupportedOperationException("仅用于离线编译检查")

    override fun close(): Unit = throw UnsupportedOperationException("仅用于离线编译检查")

    companion object {
        @JvmStatic
        fun openOrCreateDatabase(file: File, factory: Any?): SQLiteDatabase =
            throw UnsupportedOperationException("仅用于离线编译检查")
    }
}
