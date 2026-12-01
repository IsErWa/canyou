package android.media

import android.content.Context

/** 探针用的 `MediaScannerConnection` 替身：只声明登记下载文件用到的静态方法 */
class MediaScannerConnection {

    companion object {
        fun scanFile(context: Context?, paths: Array<String>?, mimeTypes: Array<String>?, callback: Any?) = Unit
    }
}
