package android

/** `AndroidManifest.xml` 里声明的权限常量：外壳代码按名字引用，避免手写字符串 */
class Manifest {
    object permission {
        const val READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
        const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }
}

/** 只声明外壳用到的系统资源 id（真实值取 AOSP 的 public.xml） */
class R {
    class layout {
        companion object {
            const val simple_spinner_item = 0x01090008
        }
    }

    class drawable {
        companion object {
            const val stat_sys_download = 0x01080095
            const val stat_sys_download_done = 0x01080096
        }
    }
}
