package android.view

import android.content.Context
import android.graphics.drawable.Drawable

open class View(context: Context?) {

    companion object {
        const val VISIBLE = 0
        const val INVISIBLE = 4
        const val GONE = 8
        const val IMPORTANT_FOR_ACCESSIBILITY_NO = 2
    }

    object MeasureSpec {
        const val UNSPECIFIED = 0
        const val EXACTLY = 0x40000000
        const val AT_MOST = -0x80000000

        fun getSize(measureSpec: Int): Int = measureSpec and 0x3fffffff

        fun getMode(measureSpec: Int): Int = measureSpec and 0x3fffffff.inv()

        fun makeMeasureSpec(size: Int, mode: Int): Int =
            (size and 0x3fffffff) or (mode and 0x3fffffff.inv())
    }

    val measuredHeight: Int get() = 0
    val measuredWidth: Int get() = 0

    protected open fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = Unit

    fun interface OnClickListener {
        fun onClick(v: View?)
    }

    open var layoutParams: ViewGroup.LayoutParams? = null

    var visibility: Int = VISIBLE

    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit

    fun setOnClickListener(listener: OnClickListener?) = Unit

    fun setBackground(background: Drawable?) = Unit

    fun setBackgroundColor(color: Int) = Unit

    fun setElevation(elevation: Float) = Unit

    fun setMinimumHeight(minHeight: Int) = Unit

    fun setMinimumWidth(minWidth: Int) = Unit

    fun setAlpha(alpha: Float) = Unit

    fun setEnabled(enabled: Boolean) = Unit

    fun setClickable(clickable: Boolean) = Unit

    fun setFocusable(focusable: Boolean) = Unit

    fun setSelected(selected: Boolean) = Unit

    fun setImportantForAccessibility(mode: Int) = Unit

    fun setContentDescription(contentDescription: CharSequence?) = Unit

    fun setClipToOutline(clipToOutline: Boolean) = Unit

    /** 真实签名是 `setStateListAnimator(StateListAnimator?)`；替身不引入该类，传 null 时语义一致 */
    fun setStateListAnimator(animator: Any?) = Unit
}

open class ViewGroup(context: Context?) : View(context) {

    val childCount: Int get() = 0

    fun getChildAt(index: Int): View = throw UnsupportedOperationException("Compile-only Android stub")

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

        fun setMargins(left: Int, top: Int, right: Int, bottom: Int) = Unit

        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }

    open fun addView(child: View?) = Unit

    open fun addView(child: View?, params: LayoutParams?) = Unit

    fun setClipToPadding(clipToPadding: Boolean) = Unit
}

object Gravity {
    const val CENTER = 17
    const val CENTER_HORIZONTAL = 1
    const val CENTER_VERTICAL = 16
    const val TOP = 48
    const val BOTTOM = 80
    const val START = 8388611
    const val END = 8388613
}
