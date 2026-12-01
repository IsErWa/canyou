package com.iserwa.canyou.api

import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.store.DownloadFileEntry
import com.iserwa.canyou.store.DownloadRecord
import com.iserwa.canyou.store.DownloadStore
import java.io.OutputStream

/**
 * `share/download.go` 的 `DownloadRecorder`：记账授权设备的下载与预览传输。
 *
 * 请求发起时立刻在存储里插入一条 running 记录，同时登记进内存 active 表，
 * 供面板显示「下载中数量」；传输结束时把 running 记录改写为 done / aborted，
 * 附上起止时间、实际下发字节与声明总大小。打包/预览的文件明细在 [begin] 时随记录落库。
 *
 * 请求没带合法设备指纹时 [begin] 返回 null（处理器照常继续、零开销），
 * 与 PC 版传 nil recorder 的降级路径一致。
 */
class DownloadRecorder(
    /** 记录存储；[DownloadsApi] 与探针都要直接查它 */
    val store: DownloadStore,
    /** 时钟注入点：记录里的 RFC3339Nano 起止时间；探针用它固定时间轴 */
    private val now: () -> String = { GoTime.rfc3339Nano(System.currentTimeMillis()) },
) : TransferTracker {

    private val lock = Any()

    private var sequence = 0L

    private val active = HashMap<Long, TrackedTransfer>()

    override fun begin(
        request: HttpRequest,
        kind: String,
        name: String,
        files: List<TransferFile>,
        count: Int,
        total: Long,
    ): Transfer? {
        val did = deviceIdOf(request)
        if (did.isEmpty()) return null
        val capped = capFiles(files)
        val actualCount = if (count == 0) capped.size else count
        val handle = TrackedTransfer(this, did, kind, name, capped, actualCount)
        if (total > 0) handle.total = total
        synchronized(lock) {
            sequence++
            handle.id = sequence
            active[handle.id] = handle
        }
        val started = now()
        handle.started = started
        try {
            val stored = store.start(
                did,
                DownloadRecord(
                    kind = kind,
                    name = name,
                    files = capped.map { DownloadFileEntry(it.name, it.size, it.modified) },
                    count = actualCount,
                    total = total,
                    started = started,
                ),
            )
            handle.storageId = stored.id
        } catch (e: Exception) {
            // 记账失败不影响传输本身（与 PC 版只打日志一致）
            System.err.println("下载记账启动失败: ${e.message}")
        }
        return handle
    }

    /** 该设备当前在途的传输数量，供面板徽标与「下载中」统计 */
    fun activeCount(did: String): Int = synchronized(lock) { active.values.count { it.did == did } }

    /** 全设备在途数（安卓通知栏用）：不分 did 的求和，与 [activeCount] 同一张表 */
    fun activeTotal(): Int = synchronized(lock) { active.size }

    /** 注销在途登记；[complete] 里调用，幂等 */
    private fun retire(id: Long) {
        synchronized(lock) { active.remove(id) }
    }

    private class TrackedTransfer(
        private val recorder: DownloadRecorder,
        val did: String,
        private val kind: String,
        private val name: String,
        private val files: List<TransferFile>,
        private val count: Int,
    ) : Transfer {

        var id: Long = 0
        var storageId: Long = 0
        var started: String = ""
        var total: Long = 0
        private var bytes: Long = 0
        private var done = false

        override fun wrap(out: OutputStream): OutputStream = CountingStream(out)

        override fun complete(request: HttpRequest, declaredLength: Long?, aborted: Boolean) {
            synchronized(this) {
                if (done) return
                done = true
            }
            recorder.retire(id)
            val status = if (aborted || request.aborted) "aborted" else "done"
            if (declaredLength != null && declaredLength >= 0) total = declaredLength
            if (storageId == 0L) return
            try {
                recorder.store.finish(did, storageId, recorder.now(), bytes, total, status)
            } catch (e: Exception) {
                System.err.println("下载记账收尾失败: ${e.message}")
            }
        }

        /** 对应 `countingWriter`：只数字节，不缓存也不改写内容 */
        private inner class CountingStream(private val sink: OutputStream) : OutputStream() {

            override fun write(b: Int) {
                sink.write(b)
                synchronized(this@TrackedTransfer) { bytes++ }
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len == 0) return
                sink.write(b, off, len)
                synchronized(this@TrackedTransfer) { bytes += len }
            }

            override fun flush() = sink.flush()

            override fun close() = sink.close()
        }
    }

    companion object {

        /** 单条记录最多留存的文件明细条目数；真实条目数另由 `count` 保存 */
        const val MAX_STORED_FILES = 500

        /** 复制并截断文件明细清单，避免把上层列表别名出去或落库超大列表 */
        fun capFiles(files: List<TransferFile>): List<TransferFile> =
            if (files.size > MAX_STORED_FILES) files.subList(0, MAX_STORED_FILES).toList() else files.toList()
    }
}
