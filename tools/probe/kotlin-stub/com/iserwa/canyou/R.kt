package com.iserwa.canyou

/**
 * `android/` 离线编译检查用的应用资源 id 替身。
 *
 * 真实文件由 AGP 在构建期生成到 `build/generated/`；没有 Gradle 的环境下
 * `scripts/check-kotlin.ps1` 把本文件一起喂给 kotlinc。字段值随意，只要求名字
 * 与 `android/app/src/main/res/drawable/` 下的文件名一致。
 */
object R {
    object drawable {
        const val ic_home = 1
        const val ic_settings = 2
        const val ic_speed = 3
        const val ic_copy = 4
        const val ic_open = 5
        const val ic_stop = 6
        const val ic_play = 7
        const val ic_folder = 8
        const val ic_upload = 9
        const val ic_wifi = 10
        const val ic_hash = 11
        const val ic_lock = 12
        const val ic_refresh = 13
        const val ic_chevron = 14
        const val ic_chevron_down = 15
        const val ic_close = 16
        const val ic_link = 17
        const val qr_scan_frame = 18
        const val ic_stat_canyou = 19
    }

    object style {
        const val Theme_Canyou_Dialog = 1
    }
}
