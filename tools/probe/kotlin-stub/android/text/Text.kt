package android.text

interface Editable : CharSequence

interface TextWatcher {
    fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int)

    fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int)

    fun afterTextChanged(s: Editable?)
}

object InputType {
    const val TYPE_CLASS_NUMBER = 2
    const val TYPE_CLASS_TEXT = 1
    const val TYPE_NUMBER_FLAG_DECIMAL = 8192
}
