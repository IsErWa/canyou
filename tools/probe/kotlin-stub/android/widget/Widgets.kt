package android.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.text.TextUtils
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup

open class TextView(context: Context?) : View(context) {
    // 已知能力边界（K-54）：真机 EditText.getText() 返回 Editable，Kotlin 的合成属性
    // 因此收窄成 Editable，`edit.text = "x"` 会编译失败。Kotlin 里无法用 override 收窄 var，
    // 所以替身只能用 CharSequence? —— 这一类「Java 重载签名差异」只剩真 Gradle 构建能拦住，
    // 见 scripts\check-android.ps1。
    open var text: CharSequence? = null

    // 真 API 的另一个重载必须有：EditText 的 `text` 在真机上是 Editable，源码只能用
    // setText(CharSequence) 赋值。Kotlin 里它和 `var text` 的 setter 同 JVM 签名就会冲突，
    // 所以给个不同的 JVM 名 —— Kotlin 源码仍按名字 `setText` 解析，语义不变。
    @JvmName("setTextChars")
    fun setText(text: CharSequence?) = Unit

    fun setText(resId: Int) = Unit

    var textSize: Float = 0f
    var hint: CharSequence? = null
    var gravity: Int = 0
    var letterSpacing: Float = 0f

    fun setTextColor(color: Int) = Unit

    fun setTextColor(color: ColorStateList?) = Unit

    fun setHintTextColor(color: Int) = Unit

    fun setTypeface(tf: Typeface?) = Unit

    fun setTypeface(tf: Typeface?, style: Int) = Unit

    fun setLineSpacing(add: Float, mult: Float) = Unit

    fun setSingleLine(singleLine: Boolean) = Unit

    fun setMaxLines(maxLines: Int) = Unit

    fun setEllipsize(where: TextUtils.TruncateAt?) = Unit

    fun setAllCaps(allCaps: Boolean) = Unit

    fun setAutoSizeTextTypeUniformWithConfiguration(min: Int, max: Int, step: Int, unit: Int) = Unit
}

open class Button(context: Context?) : TextView(context)

open class RadioButton(context: Context?) : Button(context) {
    fun setChecked(checked: Boolean) = Unit

    fun setButtonTintList(tint: ColorStateList?) = Unit
}

open class EditText(context: Context?) : TextView(context) {
    var inputType: Int = 0

    fun addTextChangedListener(watcher: TextWatcher) = Unit
}

open class ImageView(context: Context?) : View(context) {

    enum class ScaleType { FIT_CENTER, CENTER_CROP }

    fun setImageBitmap(bitmap: Bitmap?) = Unit

    fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) = Unit

    fun setScaleType(type: ScaleType) = Unit

    fun setAdjustViewBounds(adjustViewBounds: Boolean) = Unit

    fun setColorFilter(color: Int, mode: PorterDuff.Mode) = Unit
}

open class ScrollView(context: Context?) : ViewGroup(context) {
    fun setFillViewport(fillViewport: Boolean) = Unit
}

open class LinearLayout(context: Context?) : ViewGroup(context) {

    companion object {
        const val HORIZONTAL = 0
        const val VERTICAL = 1
    }

    var orientation: Int = HORIZONTAL
    var gravity: Int = 0

    class LayoutParams : ViewGroup.LayoutParams {
        var weight: Float = 0f

        constructor(width: Int, height: Int) : super(width, height)

        constructor(width: Int, height: Int, weight: Float) : super(width, height, weight) {
            this.weight = weight
        }
    }
}

open class AdapterView<T>(context: Context?) : ViewGroup(context) {

    interface OnItemSelectedListener {
        fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long)

        fun onNothingSelected(parent: AdapterView<*>?)
    }
}

class Spinner(context: Context?) : AdapterView<Any>(context) {
    var adapter: SpinnerAdapter? = null
    val selectedItemPosition: Int = 0

    fun setSelection(position: Int) = Unit

    fun setOnItemSelectedListener(listener: OnItemSelectedListener?) = Unit
}

interface SpinnerAdapter

open class ArrayAdapter<T>(context: Context?, resource: Int, objects: List<T>) : SpinnerAdapter

class Toast private constructor() {

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1

        fun makeText(context: Context?, text: CharSequence?, duration: Int): Toast = Toast()
    }

    fun show() = Unit
}
