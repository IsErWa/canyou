package android.graphics

class Bitmap private constructor() {

    enum class Config { ARGB_8888 }

    companion object {
        fun createBitmap(pixels: IntArray, width: Int, height: Int, config: Config): Bitmap = Bitmap()
    }
}

object Color {
    const val BLACK = -16777216
    const val WHITE = -1
}
