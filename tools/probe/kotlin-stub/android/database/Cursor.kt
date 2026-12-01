@file:Suppress("UNUSED_PARAMETER")

package android.database

/**
 * `android.database.Cursor` 的离线编译替身（与 BuildConfig 替身同一条路子，K-28）。
 *
 * 只声明 `store/SqlSession.kt` 用到的方法，签名与真实 Android API 保持一致；
 * 真正跑在设备上的永远是 `android.jar` 里的实现，这个文件不进 APK。
 */
interface Cursor : java.io.Closeable {

    fun moveToFirst(): Boolean

    fun moveToNext(): Boolean

    fun isNull(columnIndex: Int): Boolean

    fun getString(columnIndex: Int): String

    override fun close()
}
