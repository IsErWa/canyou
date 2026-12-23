package android.content

/** AOSP 同名接口的最小替身：面板用单选对话框切换本机 IP */
interface DialogInterface {

    fun cancel() = Unit

    fun dismiss() = Unit

    fun interface OnClickListener {
        fun onClick(dialog: DialogInterface?, which: Int)
    }
}
