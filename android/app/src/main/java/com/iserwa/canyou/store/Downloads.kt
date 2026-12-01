package com.iserwa.canyou.store

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.OffsetDateTime

/**
 * `internal/storage/downloads.go` 的等价移植：下载记录按设备指纹（did）分桶，
 * 每设备只写、只查自己的记录；子桶内以自增 id（8 字节大端）为键，
 * `!retention` 前缀键存该设备的保留条数（与数字键天然不冲突）。
 *
 * 为什么先抽象出「有序键值桶」：PC 版这套语义（游标从后往前扫、按 8 字节键比大小、
 * 用非数字键放设置）完全是建立在 bbolt 的「有序 KV + Sequence」上的。移植时把这一层
 * 留成接口，语义就与 PC 逐行对应；A2-10 的 SQLite 实现与探针用的内存实现各自只是
 * 换一种存法，不会各写一套业务规则。
 */
data class DownloadRecord(
    val id: Long = 0,
    val kind: String = "",
    val name: String = "",
    /** 打包/单文件记录的条目明细；preview 记录为空 */
    val files: List<DownloadFileEntry> = emptyList(),
    val count: Int = 0,
    val total: Long = 0,
    val bytes: Long = 0,
    /** RFC3339Nano */
    val started: String = "",
    /** RFC3339Nano；running 时为空 */
    val ended: String = "",
    /** running / done / aborted */
    val status: String = "",
)

/** 对应 `storage.DownloadFile` */
data class DownloadFileEntry(
    val name: String,
    val size: Long,
    /** RFC3339Nano；零时间给空串（Go 的 `omitempty`） */
    val modified: String = "",
)

/**
 * 有序键值桶，对应 bbolt 的一个 Bucket：键按**无符号字节序**升序，
 * 另外带一个持久化的自增序号（bbolt 的 `NextSequence`）。
 *
 * 实现必须保证同一时刻只有一个写者在用（PC 版靠 bbolt 的写事务串行化）。
 */
interface DownloadBucket {

    /** 自增序号：从 1 开始，删除记录不会回退 */
    fun nextSequence(): Long

    fun get(key: ByteArray): ByteArray?

    fun put(key: ByteArray, value: ByteArray)

    fun delete(key: ByteArray)

    /** 升序全量快照（含 `!retention` 这类非 8 字节键） */
    fun entries(): List<Pair<ByteArray, ByteArray>>
}

/** 顶层 `downloads` 桶：按 did 分子桶 */
interface DownloadDb {

    /** 只读打开；桶不存在返回 null */
    fun bucket(did: String): DownloadBucket?

    /** 写入前调用，等价于 `CreateBucketIfNotExists` */
    fun open(did: String): DownloadBucket

    /** 已存在的子桶（按 did）；`MarkStaleRunning` 需要遍历全部设备 */
    fun bucketNames(): List<String>
}

class DownloadStore(private val db: DownloadDb) {

    /**
     * 传输发起时插入一条 running 记录，返回带 ID 的记录供 [finish] 更新；
     * 插入后立即按设备上限裁剪。
     */
    fun start(did: String, record: DownloadRecord): DownloadRecord {
        if (did.isEmpty() || !validKind(record.kind)) throw IllegalArgumentException(INVALID_ARGS)
        var stored = record.copy(status = "running", ended = "")
        if (stored.count == 0) stored = stored.copy(count = stored.files.size)
        val bucket = db.open(did)
        stored = stored.copy(id = bucket.nextSequence())
        bucket.put(msgKey(stored.id), encode(stored))
        prune(bucket)
        return stored
    }

    /**
     * 传输结束时把 running 记录改写为 done / aborted；preview 类型若与最近一条
     * 同文件预览在合并窗口内，则并入历史条目并删除当前 running 记录。
     * 目标 ID 不存在（清空/裁剪后消失）视为无操作。
     */
    fun finish(did: String, id: Long, ended: String, bytes: Long, total: Long, status: String) {
        if (did.isEmpty() || id <= 0) throw IllegalArgumentException(INVALID_ARGS)
        val finalStatus = if (status == "done" || status == "aborted") status else "done"
        val bucket = db.bucket(did) ?: return
        val key = msgKey(id)
        val raw = bucket.get(key) ?: return
        val record = decode(raw)
        if (record.kind == "preview" && finalStatus == "done") {
            val recent = recentPreview(bucket, record)
            if (recent != null) {
                val merged = recent.first.copy(
                    bytes = recent.first.bytes + bytes,
                    total = recent.first.total + total,
                    count = recent.first.count + 1,
                    ended = ended,
                )
                bucket.put(recent.second, encode(merged))
                bucket.delete(key)
                return
            }
        }
        bucket.put(
            key,
            encode(record.copy(ended = ended, bytes = bytes, total = total, status = finalStatus)),
        )
    }

    /**
     * 直接落一条已完成记录（无 running 阶段）；preview 若在合并窗口内仍会与最近
     * 一条同文件预览合并。
     */
    fun append(did: String, record: DownloadRecord): DownloadRecord {
        if (did.isEmpty() || !validKind(record.kind)) throw IllegalArgumentException(INVALID_ARGS)
        var stored = record
        if (stored.status.isEmpty()) stored = stored.copy(status = "done")
        if (stored.count == 0) stored = stored.copy(count = stored.files.size)
        val bucket = db.open(did)
        if (stored.kind == "preview" && stored.status == "done") {
            val recent = recentPreview(bucket, stored)
            if (recent != null) {
                val merged = recent.first.copy(
                    bytes = recent.first.bytes + stored.bytes,
                    total = recent.first.total + stored.total,
                    count = recent.first.count + 1,
                    ended = stored.ended,
                )
                bucket.put(recent.second, encode(merged))
                // 与 Go 一致：合并分支不分配新 ID，返回的仍是入参记录
                return stored
            }
        }
        stored = stored.copy(id = bucket.nextSequence())
        bucket.put(msgKey(stored.id), encode(stored))
        prune(bucket)
        return stored
    }

    /** 最近的下载记录，按时间倒序（最新在前） */
    fun load(did: String, limit: Int): List<DownloadRecord> {
        val capped = if (limit <= 0 || limit > MAX_VIEW) DEFAULT_VIEW else limit
        val bucket = db.bucket(did) ?: return emptyList()
        val out = ArrayList<DownloadRecord>(capped)
        for ((key, value) in bucket.entries().asReversed()) {
            if (key.size != 8) continue
            if (out.size >= capped) break
            out.add(decode(value))
        }
        return out
    }

    /** 设置设备保留条数，0 表示不自动删除；立即按新上限裁剪 */
    fun setRetention(did: String, limit: Int) {
        if (limit < 0 || limit > MAX_RETENTION) throw IllegalArgumentException(RETENTION_RANGE)
        val bucket = db.open(did)
        bucket.put(RETENTION_KEY, limit.toString().toByteArray(Charsets.UTF_8))
        prune(bucket)
    }

    /** 读取设备保留条数；未设置返回 0 */
    fun retention(did: String): Int {
        val bucket = db.bucket(did) ?: return 0
        val raw = bucket.get(RETENTION_KEY) ?: return 0
        val parsed = String(raw, Charsets.UTF_8).toIntOrNull()
        if (parsed == null || parsed < 0) throw IllegalStateException(RETENTION_CORRUPT)
        return parsed
    }

    /** 清空设备全部下载记录（保留条数设置不动），返回删除条数 */
    fun clear(did: String): Int {
        val bucket = db.bucket(did) ?: return 0
        var removed = 0
        for ((key, _) in bucket.entries()) {
            if (key.size != 8) continue
            bucket.delete(key)
            removed++
        }
        return removed
    }

    /**
     * 按 id 选择性删除本设备记录，返回实际删除条数。
     * 仍在传输中的 running 记录一律跳过；目标 id 不存在视为无操作。
     */
    fun delete(did: String, ids: List<Long>): Int {
        if (did.isEmpty() || ids.isEmpty()) return 0
        val bucket = db.bucket(did) ?: return 0
        var removed = 0
        for (id in ids) {
            if (id <= 0) continue
            val key = msgKey(id)
            val raw = bucket.get(key) ?: continue
            val record = try {
                decode(raw)
            } catch (e: IllegalStateException) {
                continue
            }
            if (record.status == "running") continue
            bucket.delete(key)
            removed++
        }
        return removed
    }

    /**
     * 把所有设备里残留的 running 记录改写为 aborted：进程重启前未收尾的传输
     * 不可能再被更新。服务启动时调用一次。
     */
    fun markStaleRunning() {
        for (did in db.bucketNames()) {
            val bucket = db.bucket(did) ?: continue
            for ((key, value) in bucket.entries()) {
                if (key.size != 8) continue
                val record = try {
                    decode(value)
                } catch (e: IllegalStateException) {
                    continue
                }
                if (record.status != "running") continue
                bucket.put(key, encode(record.copy(status = "aborted")))
            }
        }
    }

    /**
     * 从最新条目向后探测可合并的同文件预览记录：跳过非数字键与自身/未完成记录，
     * 只看最近 8 条；记录乱序或超窗就不再向前探测（照 Go 的 `recentPreview`）。
     */
    private fun recentPreview(
        bucket: DownloadBucket,
        record: DownloadRecord,
    ): Pair<DownloadRecord, ByteArray>? {
        var scanned = 0
        for ((key, value) in bucket.entries().asReversed()) {
            if (key.size != 8) continue
            if (beLong(key) == record.id) continue
            if (++scanned > PREVIEW_SCAN_LIMIT) break
            val candidate = try {
                decode(value)
            } catch (e: IllegalStateException) {
                continue
            }
            if (candidate.kind != "preview" || candidate.name != record.name || candidate.status != "done") continue
            val ended = parseRfc3339Nano(candidate.ended)
            val started = parseRfc3339Nano(record.started)
            if (ended == null || started == null || started - ended > PREVIEW_MERGE_MS) return null
            return candidate to key
        }
        return null
    }

    /** 按设备保留条数淘汰最旧记录；0 或非法值表示不自动删除（照 `pruneDownloads`） */
    private fun prune(bucket: DownloadBucket) {
        val raw = bucket.get(RETENTION_KEY) ?: return
        val limit = String(raw, Charsets.UTF_8).toIntOrNull() ?: 0
        if (limit <= 0) return
        val keys = bucket.entries().map { it.first }.filter { it.size == 8 }
        for (index in 0 until keys.size - limit) {
            bucket.delete(keys[index])
        }
    }

    private fun validKind(kind: String): Boolean = kind == "file" || kind == "zip" || kind == "preview"

    companion object {
        /** 面板单次拉取条数 */
        const val DEFAULT_VIEW = 200

        const val MAX_VIEW = 500

        const val MAX_RETENTION = 100000

        /** 同文件预览在窗口内合并为一条，避免 Range 续传刷屏 */
        const val PREVIEW_MERGE_MS = 5L * 60 * 1000

        /** `recentPreview` 最多向前探这么多条 */
        const val PREVIEW_SCAN_LIMIT = 8

        const val INVALID_ARGS = "下载记录参数非法"

        const val RETENTION_RANGE = "保留条数必须为 0–100000 的整数（0 为不自动删除）"

        const val RETENTION_CORRUPT = "下载保留条数设置损坏"

        /** 子桶内放保留条数的键；字节值大于 8 字节数字键，倒序扫描时天然排在最后 */
        val RETENTION_KEY: ByteArray = "!retention".toByteArray(Charsets.UTF_8)

        /** 自增 id 的 8 字节大端键（照 `msgKey`） */
        fun msgKey(id: Long): ByteArray {
            val key = ByteArray(8)
            for (index in 0 until 8) {
                key[index] = (id ushr (56 - index * 8)).toByte()
            }
            return key
        }

        fun beLong(key: ByteArray): Long {
            var value = 0L
            for (index in 0 until 8) {
                value = (value shl 8) or (key[index].toLong() and 0xff)
            }
            return value
        }

        /** 无符号字节序比较（Go 的 `bytes.Compare`） */
        fun compareBytes(a: ByteArray, b: ByteArray): Int {
            val common = minOf(a.size, b.size)
            for (index in 0 until common) {
                val left = a[index].toInt() and 0xff
                val right = b[index].toInt() and 0xff
                if (left != right) return left - right
            }
            return a.size - b.size
        }

        /** `time.Parse(time.RFC3339Nano, …)` 的毫秒等价物；格式不对返回 null */
        fun parseRfc3339Nano(text: String): Long? {
            if (text.isEmpty()) return null
            return try {
                OffsetDateTime.parse(text).toInstant().toEpochMilli()
            } catch (e: Exception) {
                null
            }
        }

        /**
         * 记录的落库编码。外部看不到这个格式（`/api/downloads` 的 JSON 由 API 层重写），
         * 因此用定长二进制而不是 JSON，省掉一个解析器；顺序与字段一一对应，便于对拍。
         */
        fun encode(record: DownloadRecord): ByteArray {
            val buffer = ByteArrayOutputStream(128)
            DataOutputStream(buffer).use { out ->
                out.writeLong(record.id)
                writeText(out, record.kind)
                writeText(out, record.name)
                out.writeInt(record.files.size)
                for (file in record.files) {
                    writeText(out, file.name)
                    out.writeLong(file.size)
                    writeText(out, file.modified)
                }
                out.writeInt(record.count)
                out.writeLong(record.total)
                out.writeLong(record.bytes)
                writeText(out, record.started)
                writeText(out, record.ended)
                writeText(out, record.status)
            }
            return buffer.toByteArray()
        }

        fun decode(raw: ByteArray): DownloadRecord {
            try {
                DataInputStream(ByteArrayInputStream(raw)).use { input ->
                    val id = input.readLong()
                    val kind = readText(input)
                    val name = readText(input)
                    val count = input.readInt()
                    val files = ArrayList<DownloadFileEntry>(count)
                    for (index in 0 until count) {
                        files.add(DownloadFileEntry(readText(input), input.readLong(), readText(input)))
                    }
                    return DownloadRecord(
                        id = id,
                        kind = kind,
                        name = name,
                        files = files,
                        count = input.readInt(),
                        total = input.readLong(),
                        bytes = input.readLong(),
                        started = readText(input),
                        ended = readText(input),
                        status = readText(input),
                    )
                }
            } catch (e: Exception) {
                throw IllegalStateException("下载记录损坏", e)
            }
        }

        private fun writeText(out: DataOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size)
            out.write(bytes)
        }

        private fun readText(input: DataInputStream): String {
            val size = input.readInt()
            if (size < 0) throw IllegalStateException("下载记录损坏")
            val bytes = ByteArray(size)
            input.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}
