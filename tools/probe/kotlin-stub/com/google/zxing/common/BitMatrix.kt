package com.google.zxing.common

class BitMatrix(private val width: Int, private val height: Int) {
    private val bits = BooleanArray(width * height)

    fun get(x: Int, y: Int): Boolean = bits[y * width + x]

    fun set(x: Int, y: Int) {
        bits[y * width + x] = true
    }
}
