package android.view

import android.content.Context

open class View(context: Context?) {

    fun interface OnClickListener {
        fun onClick(v: View?)
    }

    open var layoutParams: ViewGroup.LayoutParams? = null

    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit

    fun setOnClickListener(listener: OnClickListener?) = Unit
}

open class ViewGroup(context: Context?) : View(context) {

    open class LayoutParams {
        var width: Int
        var height: Int

        constructor(width: Int, height: Int) {
            this.width = width
            this.height = height
        }

        constructor(width: Int, height: Int, weight: Float) {
            this.width = width
            this.height = height
        }

        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }

    open fun addView(child: View?) = Unit

    open fun addView(child: View?, params: LayoutParams?) = Unit
}

object Gravity {
    const val CENTER_VERTICAL = 16
}
