package com.iserwa.canyou.app

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * A3-3：面板二维码。PC 用 `go-qrcode` 画到 winc 的 ImageView 上，安卓用 ZXing 出同样的黑白方块；
 * 内容同为 `访问地址`（`http://IP:端口`），扫码后浏览器直接进门禁/目录页。
 */
object QrCode {

    /** 失败（端口为空、内容过长）返回 null，面板显示占位文案 */
    fun bitmap(text: String, size: Int = 512): Bitmap? {
        val matrix = try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        } catch (e: Exception) {
            return null
        }
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}
