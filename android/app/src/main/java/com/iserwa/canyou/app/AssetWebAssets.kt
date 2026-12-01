package com.iserwa.canyou.app

import android.content.res.AssetManager
import com.iserwa.canyou.api.WebAssets
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * A1-2 / A3-1：APK assets 里的前端资源。
 *
 * Gradle 的 `syncWebuiAssets` 在构建期把 `internal/webui/{templates,styles,scripts}`
 * 原样拷到 APK 的 `assets/webui` 下（favicon 也一并拷成 `webui/favicon.ico`），所以这里读到的
 * 与 PC 的 `go:embed` 是同一批文件，安卓侧不维护第二份。
 */
class AssetWebAssets(
    private val assets: AssetManager,
    private val root: String = "webui",
) : WebAssets {

    override fun readText(path: String): String? = try {
        assets.open("$root/$path").use { String(it.readBytes(), StandardCharsets.UTF_8) }
    } catch (e: IOException) {
        null
    }

    /** 读二进制资产（favicon）；缺失返回 null，由 [ShareServer] 的 `/favicon.ico` 报错 */
    fun readBytes(path: String): ByteArray? = try {
        assets.open("$root/$path").use { it.readBytes() }
    } catch (e: IOException) {
        null
    }
}
