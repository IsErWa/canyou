package com.iserwa.canyou.app

import com.iserwa.canyou.api.GoJsonWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * A3-5：App 自己的设备指纹在服务启动后免密登记。
 *
 * 走的是和浏览器完全相同的链路：`POST /gate/unlock`（JSON，明文密码），并带上
 * `X-Device-ID`。这样门禁里的「已授权名单」与前端看到的是同一份，不存在绕过校验的旁路。
 *
 * 用 [HttpURLConnection] 而不是 `java.net.http`：前者在 Android 与桌面 JVM 都稳定可用，
 * 且这里只需要一次 3 秒内的小请求。
 */
object SelfEnroll {

    /** 与前端 `canyouDeviceType()` 的 Android 分支一致，服务端会在其后拼 IP 尾段 */
    const val DEVICE_NAME = "Android"

    private const val TIMEOUT_MS = 3000

    /** 成功条件与浏览器一致：HTTP 200 且响应体带 `"allowed":true` */
    fun unlock(port: Int, did: String, password: String): Boolean {
        if (port <= 0 || !DeviceRules.validId(did) || password.isEmpty()) return false
        val connection = URL("http://127.0.0.1:$port/gate/unlock").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("X-Device-ID", did)
            connection.outputStream.use { it.write(requestBody(did, password)) }
            val status = connection.responseCode
            if (status != 200) return false
            val body = connection.inputStream.use { String(it.readBytes(), StandardCharsets.UTF_8) }
            body.contains("\"allowed\":true")
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 请求体形状照 `gateUnlockRequest`：`did` / `password` / `name` 三个字符串。
     * 键顺序无关紧要（服务端按名取值），值统一走 [GoJsonWriter] 的转义。
     */
    fun requestBody(did: String, password: String): ByteArray {
        val writer = GoJsonWriter()
        writer.beginObject()
        writer.name("did")
        writer.value(did)
        writer.name("password")
        writer.value(password)
        writer.name("name")
        writer.value(DEVICE_NAME)
        writer.endObject()
        return writer.toByteArray()
    }
}
