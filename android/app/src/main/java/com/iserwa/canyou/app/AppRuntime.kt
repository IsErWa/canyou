package com.iserwa.canyou.app

import android.content.Context
import com.iserwa.canyou.store.LocalStore
import java.io.File

/**
 * A3-1 的进程级单例：前台服务与两个 Activity 共用同一个 [ServerController] 与 [LocalStore]。
 *
 * 生命周期跟「前台服务」走：服务 `onCreate` 时 [ensure]，`onDestroy` 时 [close]。
 * 服务被系统杀掉后进程也没了，重新进 App 时 [ensure] 会重新开库；`MarkStaleRunning`
 * 在 `ShareServer.start` 里把遗留的 running 记录改成 aborted（与 PC 一致）。
 */
object AppRuntime {

    private val lock = Any()

    @Volatile
    private var store: LocalStore? = null

    @Volatile
    var controller: ServerController? = null
        private set

    @Volatile
    var selfDid: String = ""

    fun ensure(context: Context): ServerController {
        controller?.let { return it }
        synchronized(lock) {
            controller?.let { return it!! }
            val app = context.applicationContext
            val localStore = store ?: LocalStore(app.filesDir).also { store = it }
            val assets = AssetWebAssets(app.assets)
            val favicon = assets.readBytes("favicon.ico")
            selfDid = SelfIdentity.loadOrCreate(app)
            val created = ServerController(
                configFile = File(app.filesDir, "config.json"),
                tempDir = app.cacheDir,
                downloads = localStore.downloads,
                devices = localStore.devices,
                messages = localStore.messages,
                assets = assets,
                favicon = favicon,
                version = AppInfo.VERSION,
            )
            created.setSelfDid(selfDid)
            controller = created
            return created
        }
    }

    /** 服务停止时释放：先停服务再关库，顺序反了会留下写了一半的记录 */
    fun close() {
        synchronized(lock) {
            controller?.stop()
            controller = null
            store?.close()
            store = null
        }
    }
}
