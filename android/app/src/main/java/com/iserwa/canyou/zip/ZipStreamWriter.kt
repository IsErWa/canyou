package com.iserwa.canyou.zip

import com.iserwa.canyou.bandwidth.RateLimiter
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Go zip 写器（非 zip64）的单条目帧开销，取自 `archive/zip/struct.go`，A0-1 已逐字节验证 */
private const val LOCAL_HEADER_LEN = 30
private const val CENTRAL_HEADER_LEN = 46
private const val END_RECORD_LEN = 22
private const val DESCRIPTOR_LEN = 16
private const val EXT_TIME_EXTRA_LEN = 9
private const val ZIP32_LIMIT = (1L shl 32) - 1
private const val ZIP_MAX_RECORDS = (1 shl 16) - 1

/** zip 规范里的压缩方法号：0=store，8=deflate */
private const val METHOD_STORE = 0
private const val METHOD_DEFLATE = 8

/** general purpose bit flag：0x08 数据描述符，0x0800 条目名为 UTF-8 */
private const val FLAG_DATA_DESCRIPTOR = 0x0008
private const val FLAG_UTF8_NAME = 0x0800

private const val COPY_BUFFER = 32 * 1024
private const val OUT_BUFFER = 32 * 1024

/** 0o644：Android 普通文件的常见权限，用于中央目录的 external attributes */
private const val DEFAULT_PERM = 0x1A4

private val NO_EXTRA = ByteArray(0)

/**
 * 待打包条目。[name] 是相对打包根的 slash 路径（zip 内条目名），[size] 与 [modifiedUnix]
 * 必须来自同一份 stat 结果 —— store 模式的 `Content-Length` 正是按这两个字段预算出来的，
 * 写入阶段不再重新探测（PC 版 `share/zip.go` 的 `zipEntry` 同此约定）。
 */
data class ZipEntrySpec(
    val name: String,
    val file: File,
    val size: Long,
    val modifiedUnix: Long,
    val perm: Int = DEFAULT_PERM,
)

/**
 * 自写 zip 写器：流式产出 store / deflate 两种模式，帧布局与 Go `archive/zip` 逐字节一致
 * （A0-1：8 条目 store 产物 1286808 字节、286 个字段 0 差异）。
 *
 * 与 PC 版 `handleZipDownload` 的分工：
 * - 打包模式与 `Content-Length` 由调用方用 [storeLength] 决定，本类只负责写字节；
 * - store 模式按声明大小写满：文件变短补零、变长截断，整包长度与预估严格相等（K-11）；
 * - deflate 模式边压边发，压缩后大小不可预估，只能分块传输。
 *
 * 相对 `tools/probe/java/ZipProbe.java`（整段读内存）的差别：条目内容一律流式转发，
 * 2 GB 的单文件也不会撑爆内存；补零改用共享的 32 KiB 零块。
 *
 * 已知边界：条目数达到 65535 或任一偏移超过 `0xFFFFFFFF` 时 Go 会切换 zip64 帧，
 * 这里没有实现 zip64，直接抛错由调用方记录日志（PC 版同样先把 store 降级为 deflate）。
 */
class ZipStreamWriter(private val out: OutputStream, private val limiter: RateLimiter? = null) {

    private val buffer = ByteArray(OUT_BUFFER)
    private var buffered = 0
    private val inBuf = ByteArray(COPY_BUFFER)
    private val outBuf = ByteArray(COPY_BUFFER)
    private val zeroBuf = ByteArray(COPY_BUFFER)
    private val records = ArrayList<Record>()
    private var offset = 0L
    private var started = false

    /** 已写出的逻辑字节数（含仍在本类缓冲里的部分）；store 模式下应与 [storeLength] 相等 */
    val bytesWritten: Long
        get() = offset

    /**
     * 写出整包（局部数据 + 中央目录 + 结束记录）。
     *
     * [store] 必须已经按 [storeLength] 的结论降级过：为 true 时要求长度可精确预估，
     * 否则内容会与调用方声明的 `Content-Length` 不符。
     */
    fun write(entries: List<ZipEntrySpec>, store: Boolean) {
        check(!started) { "ZipStreamWriter 只能写一次" }
        started = true
        check(entries.size < ZIP_MAX_RECORDS) {
            "条目数 ${entries.size} 达到 65535，需要 zip64 结束记录；PC 版此时同样只能降级，本实现不支持 zip64"
        }
        if (store) {
            check(storeLength(entries) >= 0) { "store 模式长度不可预估，调用方应先降级为 deflate" }
        }
        val deflater = if (store) null else Deflater(Deflater.DEFAULT_COMPRESSION, true) // raw deflate，同 Go
        try {
            for (entry in entries) {
                append(entry, store, deflater)
            }
            val centralOffset = offset
            for (record in records) {
                writeCentralEntry(record)
            }
            writeEndRecord(records.size, offset - centralOffset, centralOffset)
        } finally {
            deflater?.end()
        }
        drain()
    }

    // ---- 条目 ----

    private fun append(entry: ZipEntrySpec, store: Boolean, deflater: Deflater?) {
        val name = entry.name.toByteArray(StandardCharsets.UTF_8)
        val extra = extendedTimestamp(entry.modifiedUnix)
        val flags = flags(name)
        val method = if (store) METHOD_STORE else METHOD_DEFLATE
        val start = offset
        if (start >= ZIP32_LIMIT) throw IOException("zip 偏移 $start 超过 32 位上限，需要 zip64")

        writeLocalHeader(entry, name, extra, flags, method)

        val crc = CRC32()
        val compressed: Long
        val uncompressed: Long
        if (store) {
            writeStoreContent(entry, crc)
            compressed = entry.size
            uncompressed = entry.size
        } else {
            val deflated = writeDeflateContent(entry, crc, deflater!!)
            compressed = deflated.compressed
            uncompressed = deflated.uncompressed
        }
        writeDescriptor(crc.value, compressed, uncompressed)
        records.add(Record(start, name, extra, flags, method, crc.value, compressed, uncompressed, entry.modifiedUnix, entry.perm))
    }

    /** store：写满清单声明的 [ZipEntrySpec.size] 字节，不足补零、超长截断（Content-Length 不容偏差） */
    private fun writeStoreContent(entry: ZipEntrySpec, crc: CRC32) {
        var written = 0L
        try {
            FileInputStream(entry.file).use { input ->
                while (written < entry.size) {
                    val want = minOf(entry.size - written, COPY_BUFFER.toLong()).toInt()
                    val n = input.read(inBuf, 0, want)
                    if (n <= 0) break
                    crc.update(inBuf, 0, n)
                    put(inBuf, 0, n)
                    written += n
                }
            }
        } catch (e: IOException) {
            // 收集阶段之后文件被删/读中断：长度已经计入 Content-Length，只能按声明大小补零（K-11）
        }
        if (written < entry.size) writeZeros(entry.size - written, crc)
    }

    /** 向 zip 写 [count] 个零字节，CRC 也要跟着更新（Go 的补零同样经过 crc writer） */
    private fun writeZeros(count: Long, crc: CRC32) {
        var left = count
        while (left > 0) {
            val n = minOf(left, zeroBuf.size.toLong()).toInt()
            crc.update(zeroBuf, 0, n)
            put(zeroBuf, 0, n)
            left -= n
        }
    }

    /**
     * deflate：原始流压缩，边读边压边写。打不开/读中断的文件与 Go 一致按空条目写出，不补零
     * （PC 版 `appendZipEntry` 在 deflate 分支直接 `return nil`）。
     */
    private fun writeDeflateContent(entry: ZipEntrySpec, crc: CRC32, deflater: Deflater): Deflated {
        var uncompressed = 0L
        var compressed = 0L
        try {
            FileInputStream(entry.file).use { input ->
                while (true) {
                    val n = input.read(inBuf)
                    if (n <= 0) break
                    crc.update(inBuf, 0, n)
                    uncompressed += n
                    deflater.setInput(inBuf, 0, n)
                    compressed += pumpDeflater(deflater)
                }
            }
        } catch (e: IOException) {
            // 与 store 不同：压缩流没有声明长度，少读多少都不会破坏整包结构
        }
        deflater.finish()
        while (!deflater.finished()) {
            val n = deflater.deflate(outBuf)
            if (n <= 0) break
            put(outBuf, 0, n)
            compressed += n
        }
        deflater.reset()
        return Deflated(compressed, uncompressed)
    }

    private fun pumpDeflater(deflater: Deflater): Long {
        var total = 0L
        while (!deflater.needsInput()) {
            val n = deflater.deflate(outBuf)
            if (n <= 0) break
            put(outBuf, 0, n)
            total += n
        }
        return total
    }

    // ---- 帧 ----

    private fun writeLocalHeader(entry: ZipEntrySpec, name: ByteArray, extra: ByteArray, flags: Int, method: Int) {
        putSignature(3, 4)
        put16(20) // version needed to extract：2.0
        put16(flags)
        put16(method)
        put16(dosTime(entry.modifiedUnix))
        put16(dosDate(entry.modifiedUnix))
        put32(0) // crc / 双长度：置了数据描述符标志就恒为 0，真实值写在其后的描述符里
        put32(0)
        put32(0)
        put16(name.size)
        put16(extra.size)
        put(name, 0, name.size)
        put(extra, 0, extra.size)
    }

    private fun writeDescriptor(crc: Long, compressed: Long, uncompressed: Long) {
        putSignature(7, 8)
        put32(crc)
        put32(compressed)
        put32(uncompressed)
    }

    private fun writeCentralEntry(record: Record) {
        putSignature(1, 2)
        put16(0x0314) // version made by：UNIX + 2.0（Go 在 Windows 与类 Unix 下的实测值）
        put16(20)     // version needed
        put16(record.flags)
        put16(record.method)
        put16(dosTime(record.modifiedUnix))
        put16(dosDate(record.modifiedUnix))
        put32(record.crc)
        put32(record.compressed)
        put32(record.uncompressed)
        put16(record.name.size)
        put16(record.extra.size)
        put16(0) // comment 长度
        put16(0) // 起始盘号
        put16(0) // 内部属性
        put32(unixMode(record.perm))
        put32(record.offset)
        put(record.name, 0, record.name.size)
        put(record.extra, 0, record.extra.size)
    }

    private fun writeEndRecord(records: Int, centralSize: Long, centralOffset: Long) {
        if (centralOffset >= ZIP32_LIMIT || centralSize >= ZIP32_LIMIT) {
            throw IOException("zip 超过 32 位边界（offset=$centralOffset size=$centralSize），需要 zip64")
        }
        putSignature(5, 6)
        put16(0) // 本盘号
        put16(0) // 中央目录起始盘号
        put16(records)
        put16(records)
        put32(centralSize)
        put32(centralOffset)
        put16(0) // comment 长度
    }

    /**
     * 扩展时间戳 extra：tag 'UT'(0x5455)、size 5、flags 0x01、mtime 秒（LE）。
     * Go 只在 `Modified` 非零时写这段 9 字节，长度预估同样按此判定。
     */
    private fun extendedTimestamp(mtimeUnix: Long): ByteArray {
        if (mtimeUnix == 0L) return NO_EXTRA
        val extra = ByteArray(EXT_TIME_EXTRA_LEN)
        extra[0] = 'U'.code.toByte()
        extra[1] = 'T'.code.toByte()
        put16(extra, 2, 5)
        extra[4] = 1
        put32(extra, 5, mtimeUnix)
        return extra
    }

    // ---- 底层输出 ----

    private fun putSignature(a: Int, b: Int) {
        byte('P'.code)
        byte('K'.code)
        byte(a)
        byte(b)
    }

    private fun byte(v: Int) {
        if (buffered == buffer.size) drain()
        buffer[buffered++] = v.toByte()
        offset++
    }

    private fun put16(v: Int) {
        byte(v and 0xff)
        byte((v ushr 8) and 0xff)
    }

    private fun put32(v: Long) {
        put16((v and 0xffffL).toInt())
        put16(((v ushr 16) and 0xffffL).toInt())
    }

    /** 往独立的小块（extra 字段等）里落小端整数，不经过输出缓冲 */
    private fun put16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xff).toByte()
        b[at + 1] = ((v ushr 8) and 0xff).toByte()
    }

    private fun put32(b: ByteArray, at: Int, v: Long) {
        put16(b, at, (v and 0xffffL).toInt())
        put16(b, at + 2, ((v ushr 16) and 0xffffL).toInt())
    }

    private fun put(src: ByteArray, off: Int, len: Int) {
        var at = off
        var left = len
        while (left > 0) {
            if (buffered == buffer.size) drain()
            val n = minOf(left, buffer.size - buffered)
            System.arraycopy(src, at, buffer, buffered, n)
            buffered += n
            offset += n
            at += n
            left -= n
        }
    }

    /** 落到底层流之前取限速令牌，避免「先写后等」把数据堆在 socket 缓冲里 */
    private fun drain() {
        if (buffered == 0) return
        limiter?.acquire(buffered)
        out.write(buffer, 0, buffered)
        buffered = 0
    }

    // ---- 小工具 ----

    /** Go 与 JDK 一致：数据描述符常量置位，非 ASCII 名字额外置 UTF-8 标志 0x0800 */
    private fun flags(name: ByteArray): Int {
        for (b in name) {
            if ((b.toInt() and 0x80) != 0) return FLAG_DATA_DESCRIPTOR or FLAG_UTF8_NAME
        }
        return FLAG_DATA_DESCRIPTOR
    }

    /** Go 写出的 external attributes：(0o100000|perm) << 16，A0-1 实测自参考 zip */
    private fun unixMode(perm: Int): Long = (0x8000L or perm.toLong()) shl 16

    private fun dosTime(unix: Long): Int {
        val c = calendar(unix)
        return (c.get(Calendar.HOUR_OF_DAY) shl 11) or (c.get(Calendar.MINUTE) shl 5) or (c.get(Calendar.SECOND) / 2)
    }

    private fun dosDate(unix: Long): Int {
        val c = calendar(unix)
        // MS-DOS 时间字段以 1980 为纪元，早于它的时间只能夹紧
        val year = maxOf(1980, c.get(Calendar.YEAR))
        return ((year - 1980) shl 9) or ((c.get(Calendar.MONTH) + 1) shl 5) or c.get(Calendar.DAY_OF_MONTH)
    }

    /** DOS 时间字段按本地时区写入，Go 侧同此行为（不是 UTC） */
    private fun calendar(unix: Long): Calendar = Calendar.getInstance().apply { timeInMillis = unix * 1000L }

    private class Record(
        val offset: Long,
        val name: ByteArray,
        val extra: ByteArray,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val compressed: Long,
        val uncompressed: Long,
        val modifiedUnix: Long,
        val perm: Int,
    )

    private class Deflated(val compressed: Long, val uncompressed: Long)

    companion object {
        /**
         * 预估 store 模式整包字节数，复刻 `internal/share/zip.go` 的 `storeZipLength`：
         * 返回 -1 表示触及 32 位 zip 边界（条目数、名字长度、单文件或总量），必须降级为 deflate。
         */
        fun storeLength(entries: List<ZipEntrySpec>): Long {
            if (entries.size >= ZIP_MAX_RECORDS) return -1
            var total = END_RECORD_LEN.toLong()
            for (entry in entries) {
                val name = entry.name.toByteArray(StandardCharsets.UTF_8).size.toLong()
                val size = entry.size
                val extra = if (entry.modifiedUnix != 0L) EXT_TIME_EXTRA_LEN.toLong() else 0L
                if (size < 0 || size >= ZIP32_LIMIT || name > ZIP_MAX_RECORDS.toLong()) return -1
                total += LOCAL_HEADER_LEN + name + extra + DESCRIPTOR_LEN + size +
                    CENTRAL_HEADER_LEN + name + extra
                if (total >= ZIP32_LIMIT) return -1
            }
            return total
        }
    }
}
