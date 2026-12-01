package com.google.zxing.qrcode

import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix

/** 探针只校验调用形状；真实图案由真机手测（A4-4） */
class QRCodeWriter {
    fun encode(contents: String?, format: BarcodeFormat?, width: Int, height: Int): BitMatrix =
        BitMatrix(width, height)
}
