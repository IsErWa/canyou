package android.os

import java.io.File

object Build {
    object VERSION {
        const val SDK_INT = 34
    }
}

class Bundle

interface IBinder

/** 探针跑在桌面 JVM 上：默认「有所有文件权限」，路径取用户目录下的 `Download` */
object Environment {
    const val DIRECTORY_DOWNLOADS = "Download"

    fun getExternalStoragePublicDirectory(type: String): File =
        File(System.getProperty("user.home"), type)

    fun isExternalStorageManager(): Boolean = true
}
