package com.iserwa.canyou.app

import com.iserwa.canyou.BuildConfig

/**
 * 两端共用的应用级常量。
 *
 * 这里的值必须与 PC 版一致，否则页面上的版本号、默认端口会与 PC 分出两种表现。
 */
object AppInfo {
    /** 与 `internal/config/config.go` 的 `DefaultPort` 一致（字符串，直接进输入框与 URL） */
    const val DEFAULT_PORT = "8080"

    /** 与 PC 版窗口标题同源，构建期由 Gradle 的 versionName 注入 */
    const val VERSION: String = BuildConfig.VERSION_NAME
}
