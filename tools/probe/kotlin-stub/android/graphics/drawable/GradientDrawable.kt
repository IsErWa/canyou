package android.graphics.drawable

import android.content.res.ColorStateList

/** 面板卡片/胶囊按钮用的圆角与描边（AOSP 同名签名） */
open class GradientDrawable : Drawable() {

    enum class Orientation { TOP_BOTTOM, LEFT_RIGHT }

    companion object {
        const val RECTANGLE = 0
        const val OVAL = 1
        const val LINEAR_GRADIENT = 0
    }

    fun setShape(shape: Int) = Unit

    fun setColor(argb: Int) = Unit

    fun setColor(color: ColorStateList?) = Unit

    fun setCornerRadius(radius: Float) = Unit

    fun setStroke(width: Int, color: Int) = Unit

    fun setOrientation(orientation: Orientation) = Unit

    fun setGradientType(gradient: Int) = Unit

    fun setColors(colors: IntArray) = Unit
}
