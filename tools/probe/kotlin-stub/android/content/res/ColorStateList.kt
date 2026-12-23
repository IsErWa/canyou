package android.content.res

class ColorStateList private constructor() {

    companion object {
        fun valueOf(color: Int): ColorStateList = ColorStateList()
    }
}
