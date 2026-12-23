package android.app

import android.content.Context
import android.content.DialogInterface

/** 面板只在「本机 IP」多网卡时弹一个列表，替身保留同名签名 */
class AlertDialog private constructor() {

    fun show() = Unit

    fun dismiss() = Unit

    class Builder(context: Context?) {

        constructor(context: Context?, themeResId: Int) : this(context)

        fun setTitle(title: CharSequence?): Builder = this

        fun setItems(items: Array<out CharSequence>?, listener: DialogInterface.OnClickListener?): Builder = this

        fun show(): AlertDialog = AlertDialog()
    }
}
