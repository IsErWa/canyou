package com.iserwa.canyou.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.iserwa.canyou.R
import com.iserwa.canyou.net.NetInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A3-1：常驻前台服务，持有 `ShareServer` 的整个生命周期。
 *
 * - `specialUse` + `stopWithTask=false`（见 AndroidManifest）：划掉任务卡片不杀服务，
 *   「开着就是共享」与 PC 的常驻窗口等价；
 * - 通知栏常驻，每 3 秒刷新访问地址与在途传输数（[ServerController.activeTransfers]）；
 * - `START_STICKY`：进程被杀后系统重建服务，重新按落盘配置起服务（`MarkStaleRunning`
 *   会在 `ShareServer.start` 里把上次遗留的 running 记录标成 aborted）。
 *
 * 真正「能不能启动」的校验与 [ServerController.start] 留在面板（[MainActivity]）里做，
 * 这样文案能直接弹给用户；服务这边只做幂等确认，避免用户看到「服务起来了但面板报错」。
 */
class ShareService : Service() {

    companion object {
        const val ACTION_START = "com.iserwa.canyou.action.START"
        const val ACTION_STOP = "com.iserwa.canyou.action.STOP"

        const val CHANNEL_ID = "canyou.share"
        const val NOTIFICATION_ID = 1

        const val PREFS = "canyou.service"
        private const val KEY_ENABLED = "enabled"

        private val tickerRunning = AtomicBoolean(false)

        /** 面板「启动服务」：先由 Activity 完成校验与起服务，再叫起前台服务撑住进程 */
        fun start(context: Context) {
            prefs(context).edit().putBoolean(KEY_ENABLED, true).apply()
            context.startForegroundService(Intent(context, ShareService::class.java).setAction(ACTION_START))
        }

        /** 面板「停止服务」：落盘「用户意图关停」，避免下次冷启动又自动恢复 */
        fun stop(context: Context) {
            prefs(context).edit().putBoolean(KEY_ENABLED, false).apply()
            context.startService(Intent(context, ShareService::class.java).setAction(ACTION_STOP))
        }

        /** 用户上次是否把服务「开着」；被系统杀掉后重进 App 据此自动恢复 */
        fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private var ticker: Thread? = null

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, Texts.WINDOW_TITLE, NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        prefs().edit().putBoolean(KEY_ENABLED, true).apply()
        val failure = ensureRunning()
        startForeground(NOTIFICATION_ID, notification(failure ?: statusText()))
        if (failure != null) {
            // 配置被清空/目录不可用：保持前台免得触发 ANR，但把失败原因写在通知里
            stopSelf()
            return START_NOT_STICKY
        }
        startTicker()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        tickerRunning.set(false)
        ticker = null
        AppRuntime.close()
        super.onDestroy()
    }

    /** 幂等：面板已经起过就直接用；否则按落盘配置再起一次（粘性重建走这里） */
    private fun ensureRunning(): String? = try {
        val controller = AppRuntime.ensure(this)
        controller.setSelfDid(AppRuntime.selfDid)
        if (controller.isRunning()) null else controller.start()
    } catch (e: Exception) {
        e.message ?: "启动服务失败"
    }

    private fun startTicker() {
        if (!tickerRunning.compareAndSet(false, true)) return
        ticker = Thread {
            while (tickerRunning.get()) {
                try {
                    Thread.sleep(3000)
                } catch (e: InterruptedException) {
                    break
                }
                if (!tickerRunning.get()) break
                notifyStatus()
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun notifyStatus() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            manager.notify(NOTIFICATION_ID, notification(statusText()))
        } catch (e: Exception) {
            // 通知被系统临时限制时忽略：服务本身不受影响
        }
    }

    /** 通知文案：`http://IP:端口 · 传输中 N`，没在跑就写「未运行」；每轮重新扫描网卡，换网后跟着变 */
    private fun statusText(): String {
        val controller = AppRuntime.controller ?: return Texts.STATUS_IDLE
        if (!controller.isRunning()) return Texts.STATUS_IDLE
        val config = controller.config()
        val ips = try {
            AndroidNetInfo.scan(this)
        } catch (e: Exception) {
            emptyList()
        }
        val ip = ips.getOrNull(NetInfo.preferredIndex(ips, config.selectedIp))?.ip
            ?: return Texts.HINT_NO_IP
        val transfers = controller.activeTransfers()
        val base = "http://$ip:${controller.port()}"
        return if (transfers > 0) "$base · 传输中 $transfers" else base
    }

    private fun notification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_canyou)
            .setContentTitle(Texts.WINDOW_TITLE)
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
