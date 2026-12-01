package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.queryUnescape
import java.io.OutputStream

/**
 * 下载记账的对外接口，对应 PC 版 `share.DownloadRecorder` 在处理器眼里暴露的那部分。
 *
 * 之所以先定接口后定实现：A2-7（`ZipApi`）只关心「登记一次传输、收尾写回终态」，
 * 真正的 SQLite 落库在 A2-9（`DownloadsApi` + `DownloadRecorder`）补齐；
 * 传 null 时处理器零开销、零行为变化（PC 版传 nil recorder 亦如此）。
 */
interface TransferTracker {

    /**
     * 登记一次传输；请求没带合法设备指纹时返回 null（处理器照常继续）。
     * [files] 与 [count] 是面板展开用的明细，[total] 是声明总大小（deflate 未知时为 0）。
     */
    fun begin(
        request: HttpRequest,
        kind: String,
        name: String,
        files: List<TransferFile>,
        count: Int,
        total: Long,
    ): Transfer?
}

/** 一次在途传输的句柄；必须保证 [complete] 幂等 */
interface Transfer {

    /** 包装响应体，累计实际下发字节（PC 版 `countingWriter`） */
    fun wrap(out: OutputStream): OutputStream

    /**
     * 收尾：注销在途登记并把 running 记录改写为 done / aborted。
     *
     * [declaredLength] 对应 PC 版 `countingWriter.captureHeader`：落头发完响应时
     * `Content-Length` 有值就以它为准覆盖声明总大小（单文件与 store 打包都靠这条）；
     * 未声明（chunked）则保留 [TransferTracker.begin] 给的值。
     * [aborted] 对应 Go 的 `request.Context().Err() != nil`：客户端断开后写作 aborted。
     */
    fun complete(
        request: HttpRequest,
        declaredLength: Long? = null,
        aborted: Boolean = false,
    )
}

/** 对应 `storage.DownloadFile`：记录里的每个文件明细 */
data class TransferFile(
    val name: String,
    val size: Long,
    /** RFC3339Nano，零时间给空串 */
    val modified: String,
)

/**
 * Go `device.ValidID`：8–64 位小写十六进制（前端双种子 cyrb53 拼出 26 位）。
 * 记账归属与门禁放行都靠这份判定，必须同源。
 */
fun validDeviceId(id: String?): Boolean {
    if (id == null || id.length < 8 || id.length > 64) return false
    for (c in id) {
        if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) return false
    }
    return true
}

/**
 * `share/download.go` 的 `didOf`：优先 `X-Device-ID` 头，其次 URL 的 `?did=`（多个取最后一个有效值）。
 *
 * 取值顺序与门禁的 identity 一致，保证「记账归属设备」与「放行身份」同源。查询串按 Go 的
 * `URL.Query()` 宽容解析：`;` 分隔与转义非法的键值对整对丢弃，其余照常收集。
 */
fun deviceIdOf(request: HttpRequest): String {
    val head = request.header(ApiRoutes.HEADER_DEVICE_ID)
    if (validDeviceId(head)) return head!!
    val query = request.rawQuery()
    if (query.isEmpty()) return ""
    var found = ""
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        if (pair.contains(';')) continue
        val eq = pair.indexOf('=')
        val rawKey = if (eq < 0) pair else pair.substring(0, eq)
        val rawValue = if (eq < 0) "" else pair.substring(eq + 1)
        val key = queryUnescape(rawKey) ?: continue
        if (key != "did") continue
        val value = queryUnescape(rawValue) ?: continue
        if (validDeviceId(value)) found = value
    }
    return found
}
