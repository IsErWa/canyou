package android.content.res

import java.io.FileNotFoundException
import java.io.InputStream

/** 探针里没有 APK assets；`AssetWebAssets` 会在 `open` 失败时按「资源缺失」处理 */
class AssetManager {
    fun open(fileName: String): InputStream = throw FileNotFoundException(fileName)
}

class Resources {
    class DisplayMetrics {
        val density: Float = 1f
    }

    val displayMetrics: DisplayMetrics = DisplayMetrics()
}
