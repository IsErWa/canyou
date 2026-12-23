package android.graphics

class Typeface private constructor() {

    companion object {
        const val NORMAL = 0
        const val BOLD = 1

        val DEFAULT: Typeface = Typeface()
        val DEFAULT_BOLD: Typeface = Typeface()
        val MONOSPACE: Typeface = Typeface()

        fun create(family: String?, style: Int): Typeface = Typeface()
    }
}
