package android.widget

import android.content.Context
import android.graphics.Bitmap
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup

open class TextView(context: Context?) : View(context) {
    open var text: CharSequence? = null
    var textSize: Float = 0f
    var hint: CharSequence? = null

    fun setText(resId: Int) = Unit

    fun setTextColor(color: Int) = Unit
}

open class Button(context: Context?) : TextView(context)

open class EditText(context: Context?) : TextView(context) {
    var inputType: Int = 0

    fun addTextChangedListener(watcher: TextWatcher) = Unit
}

open class ImageView(context: Context?) : View(context) {
    fun setImageBitmap(bitmap: Bitmap?) = Unit
}

open class ScrollView(context: Context?) : ViewGroup(context)

open class LinearLayout(context: Context?) : ViewGroup(context) {

    companion object {
        const val HORIZONTAL = 0
        const val VERTICAL = 1
    }

    var orientation: Int = HORIZONTAL
    var gravity: Int = 0

    class LayoutParams : ViewGroup.LayoutParams {
        constructor(width: Int, height: Int) : super(width, height)

        constructor(width: Int, height: Int, weight: Float) : super(width, height, weight)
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
