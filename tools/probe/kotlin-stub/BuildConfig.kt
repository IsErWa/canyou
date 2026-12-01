package com.iserwa.canyou

/**
 * `android/` 离线编译检查用的 BuildConfig 替身。
 *
 * 真实文件由 AGP 在构建期生成到 `build/generated/source/buildConfig/`；没有 Gradle 的环境下
 * `scripts/check-kotlin.ps1` 把本文件一起喂给 kotlinc，才能把「除 BuildConfig 之外的一切」
 * 都编译出来。字段值随意，只要求名字与 AGP 生成的一致。
 */
object BuildConfig {
    const val DEBUG = true
    const val APPLICATION_ID = "com.iserwa.canyou"
    const val BUILD_TYPE = "debug"
    const val VERSION_CODE = 1
    const val VERSION_NAME = "0.0.0"
}
