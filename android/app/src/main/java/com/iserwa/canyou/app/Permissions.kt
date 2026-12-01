package com.iserwa.canyou.app

/**
 * A3-2：权限分档的**纯决策**部分（不含任何 Android 调用），供面板、服务与桌面探针共用。
 *
 * 分档照 PLAN §6.3：
 * - `INTERNET` / `ACCESS_NETWORK_STATE` 是普通权限，装机即得，不在运行时申请；
 * - `POST_NOTIFICATIONS` 从 33 起是运行时权限；
 * - `FOREGROUND_SERVICE_SPECIAL_USE` 从 34 起是普通权限（Manifest 声明即可，不弹窗）；
 * - 全文件访问：30 起走 `MANAGE_EXTERNAL_STORAGE` + `Environment.isExternalStorageManager()`；
 *   29 没有这个开关，退回 `READ_EXTERNAL_STORAGE`。
 */
object Permissions {

    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
    const val WRITE_EXTERNAL_STORAGE = "android.permission.WRITE_EXTERNAL_STORAGE"

    /** 应用详情页里「所有文件访问权限」的系统设置动作 */
    const val ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION =
        "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"

    /** 一次申请要弹的运行时权限 + 存储权限的判定方式 */
    data class Plan(
        val runtime: List<String>,
        /** 30+：必须去系统设置里打开「所有文件访问」 */
        val needsAllFiles: Boolean,
        /** 29：退回读外部存储（写权限从 targetSdk 30 起就不再授予，所以一律不申请，K-71 后依然如此） */
        val legacyRead: Boolean,
    )

    fun plan(sdk: Int): Plan = when {
        sdk >= 33 -> Plan(listOf(POST_NOTIFICATIONS), needsAllFiles = true, legacyRead = false)
        sdk >= 30 -> Plan(emptyList(), needsAllFiles = true, legacyRead = false)
        else -> Plan(emptyList(), needsAllFiles = false, legacyRead = true)
    }

    /**
     * 存储是否已就绪。30+ 只看 `isExternalStorageManager()`；29 只看读权限。
     * 与 `share` 层的语义配套：没有这条权限时目录遍历会静默空列表，必须在面板上拦住。
     */
    fun storageReady(sdk: Int, isExternalStorageManager: Boolean, readGranted: Boolean): Boolean =
        if (sdk >= 30) isExternalStorageManager else readGranted
}
