package com.iserwa.canyou.app

import android.content.Context
import java.security.SecureRandom

/**
 * A3-4 / A3-5：App 自己的设备指纹。
 *
 * 浏览器的 `did` 由 `identity.js` 用双种子 cyrb53 指纹算出来并存进 `localStorage`；
 * App 侧没有指纹素材，直接生成一个合法值（8–64 位小写十六进制）并持久化，再把它预置给
 * WebView 的 localStorage（见 `WorkspaceActivity`）。这样「免密登记的 did」与「页面里用的 did」
 * 是同一个，设密码后不会掉回门禁页。
 */
object SelfIdentity {

    const val PREFS = "canyou.identity"

    private const val KEY = "did"

    private const val DIGITS = 26

    private val HEX = "0123456789abcdef".toCharArray()

    /** 已有合法值就沿用，否则生成并落 SharedPreferences */
    fun loadOrCreate(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null).orEmpty()
        if (DeviceRules.validId(saved)) return saved
        val did = randomDid()
        prefs.edit().putString(KEY, did).apply()
        return did
    }

    /** 26 位小写十六进制，宽度与浏览器的 `cyrb53` 拼接结果一致 */
    fun randomDid(): String {
        val bytes = ByteArray(DIGITS / 2)
        SecureRandom().nextBytes(bytes)
        val out = StringBuilder(DIGITS)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }
}
