package android.content

import android.content.res.AssetManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.net.Uri
import java.io.File

/**
 * 桌面探针用的最小 `android.content.Context` 替身（Phase 3）。
 *
 * 只声明安卓外壳真正用到的成员，签名与 AOSP 保持一致；服务/Activity 里任何“平台行为”
 * 本来就不参与桌面验证，这里给空实现即可。真正的行为由 A3-4 的浏览器手测覆盖。
 */
open class Context {

    companion object {
        const val MODE_PRIVATE = 0
        const val NOTIFICATION_SERVICE = "notification"
        const val CONNECTIVITY_SERVICE = "connectivity"
        const val CLIPBOARD_SERVICE = "clipboard"
        const val DOWNLOAD_SERVICE = "download"
    }

    val applicationContext: Context get() = this

    val filesDir: File = File("build/probe-android/files")

    val cacheDir: File = File("build/probe-android/cache")

    val assets: AssetManager = AssetManager()

    val resources: Resources = Resources()

    val packageName: String = "com.iserwa.canyou"

    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = SharedPreferences()

    fun getSystemService(name: String): Any? = null

    fun startActivity(intent: Intent) = Unit

    fun startForegroundService(intent: Intent) = Unit

    fun startService(intent: Intent): Any? = null

    fun checkSelfPermission(permission: String): Int = 0

    /** 面板图标走应用自己的 vector drawable（`R.drawable.ic_*`），替身不解析资源，只保证类型正确 */
    fun getDrawable(id: Int): Drawable? = null
}

class SharedPreferences {

    private val values = HashMap<String, Any?>()

    fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    fun edit(): Editor = Editor()

    inner class Editor {
        fun putString(key: String, value: String?): Editor {
            values[key] = value
            return this
        }

        fun putBoolean(key: String, value: Boolean): Editor {
            values[key] = value
            return this
        }

        fun apply() = Unit
    }
}

open class Intent {

    companion object {
        const val ACTION_OPEN_DOCUMENT_TREE = "android.intent.action.OPEN_DOCUMENT_TREE"
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val ACTION_GET_CONTENT = "android.intent.action.GET_CONTENT"
        const val CATEGORY_OPENABLE = "android.intent.category.OPENABLE"
        const val FLAG_GRANT_READ_URI_PERMISSION = 1
        const val FLAG_GRANT_WRITE_URI_PERMISSION = 2
    }

    private val extras = HashMap<String, Any?>()

    var action: String? = null

    var data: Uri? = null

    var type: String? = null

    constructor()

    constructor(action: String?)

    constructor(action: String?, uri: Uri?)

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context?, cls: Class<*>)

    fun setAction(action: String?): Intent {
        this.action = action
        return this
    }

    fun addFlags(flags: Int): Intent = this

    fun addCategory(category: String): Intent = this

    fun putExtra(name: String, value: String): Intent {
        extras[name] = value
        return this
    }

    fun getStringExtra(name: String): String? = extras[name] as? String
}

class ClipData {

    companion object {
        fun newPlainText(label: CharSequence?, text: CharSequence?): ClipData = ClipData()
    }
}

class ClipboardManager {
    fun setPrimaryClip(clip: ClipData) = Unit
}
