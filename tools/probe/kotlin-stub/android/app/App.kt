package android.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.view.View

/**
 * 探针用的 `Activity`/`Service` 替身。桌面只验证「外壳调了哪些 API」，不验证这些 API 的
 * 系统行为（那部分靠 A4-4 真机手测）。
 */
open class Activity : Context() {

    companion object {
        const val RESULT_OK = -1
    }

    protected open fun onCreate(savedInstanceState: Bundle?) = Unit

    protected open fun onSaveInstanceState(outState: Bundle) = Unit

    protected open fun onResume() = Unit

    protected open fun onDestroy() = Unit

    protected open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) = Unit

    open fun onBackPressed() = Unit

    val intent: Intent = Intent()

    val isFinishing: Boolean = false

    val isDestroyed: Boolean = false

    fun setContentView(view: View) = Unit

    fun requestPermissions(permissions: Array<String>, requestCode: Int) = Unit

    open fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) = Unit

    fun startActivityForResult(intent: Intent, requestCode: Int) = Unit

    fun finish() = Unit

    fun runOnUiThread(action: Runnable) = Unit
}

open class Service : Context() {

    companion object {
        const val START_STICKY = 1
        const val START_NOT_STICKY = 2
    }

    open fun onCreate() = Unit

    open fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    open fun onBind(intent: Intent?): IBinder? = null

    open fun onDestroy() = Unit

    fun startForeground(id: Int, notification: Notification) = Unit

    fun stopForeground(removeNotification: Boolean) = Unit

    fun stopSelf() = Unit
}

class Notification {

    class Builder(context: Context?, channelId: String) {
        fun setSmallIcon(icon: Int): Builder = this

        fun setContentTitle(title: CharSequence?): Builder = this

        fun setContentText(text: CharSequence?): Builder = this

        fun setContentIntent(intent: PendingIntent?): Builder = this

        fun setOngoing(ongoing: Boolean): Builder = this

        fun setAutoCancel(autoCancel: Boolean): Builder = this

        fun setProgress(max: Int, progress: Int, indeterminate: Boolean): Builder = this

        fun setOnlyAlertOnce(onlyAlertOnce: Boolean): Builder = this

        fun build(): Notification = Notification()
    }
}

class NotificationChannel(id: String, name: CharSequence?, importance: Int)

class NotificationManager {
    companion object {
        const val IMPORTANCE_LOW = 2
    }

    fun createNotificationChannel(channel: NotificationChannel) = Unit

    fun notify(id: Int, notification: Notification) = Unit

    fun cancel(id: Int) = Unit
}

class PendingIntent {
    companion object {
        const val FLAG_UPDATE_CURRENT = 134217728
        const val FLAG_IMMUTABLE = 67108864

        fun getActivity(context: Context, requestCode: Int, intent: Intent, flags: Int): PendingIntent =
            PendingIntent()
    }
}

class DownloadManager {

    class Request(uri: android.net.Uri) {
        companion object {
            const val VISIBILITY_VISIBLE_NOTIFY_COMPLETED = 2
        }

        fun setTitle(title: CharSequence?): Request = this

        fun setNotificationVisibility(visibility: Int): Request = this

        fun addRequestHeader(header: String, value: String?): Request = this

        fun setDestinationInExternalPublicDir(dirType: String, subPath: String): Request = this
    }

    fun enqueue(request: Request): Long = 0L
}
