package com.iserwa.canyou.bandwidth

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.ceil
import kotlin.math.min

/**
 * 按 IP 与全局两层共享的令牌桶限速，移植自 `internal/bandwidth/limiter.go`。
 *
 * 与 `tools/probe/java/TokenBucket.java` 的差别：探针只验证了「单桶、0 表示不限速」，
 * 生产版必须补齐 PC 的两层结构、热更新（generation 防止旧额度补进新桶）、空闲清理与
 * 每块不超过 32 KiB 的上限，否则两端在限速下的吞吐与中断行为会不同（STATUS.md K-12 的邻域）。
 */
class BandwidthManager {

    private val states = arrayOf(DirectionState(), DirectionState())
    private val updateLock = Any()

    /** 返回错误文本；null 表示已生效 */
    fun update(limits: BandwidthLimits): String? {
        limits.validate()?.let { return it }
        synchronized(updateLock) {
            states[Direction.UPLOAD.ordinal].update(limits.perIpUpload, limits.totalUpload)
            states[Direction.DOWNLOAD.ordinal].update(limits.perIpDownload, limits.totalDownload)
        }
        return null
    }

    fun open(remoteAddr: String, direction: Direction): Transfer =
        states[direction.ordinal].open(remoteAddr)
}

/** 字节/秒；0 表示该层该方向不限速 */
data class BandwidthLimits(
    val perIpUpload: Long = 0,
    val perIpDownload: Long = 0,
    val totalUpload: Long = 0,
    val totalDownload: Long = 0,
) {

    /** 与 `config.BandwidthLimits.Validate` 同文案 */
    fun validate(): String? {
        for (rate in longArrayOf(perIpUpload, perIpDownload, totalUpload, totalDownload)) {
            if (rate < 0 || rate > MAX_RATE) return "限速必须在 0–10000 MB/s 之间"
        }
        return null
    }

    companion object {
        const val DEFAULT_RATE = 10L * 1000_000
        const val MAX_RATE = 10_000L * 1000_000

        /** `config.DefaultBandwidthLimits`：四项都给 10 MB/s；零值仍表示不限速 */
        fun defaults(): BandwidthLimits =
            BandwidthLimits(DEFAULT_RATE, DEFAULT_RATE, DEFAULT_RATE, DEFAULT_RATE)
    }
}

enum class Direction { UPLOAD, DOWNLOAD }

/** 桶容量封顶 1 秒额度，且不小于 1 字节，避免小额度下永远拿不到令牌 */
private fun capacity(rate: Long): Int {
    if (rate == 0L) return 0
    return min(MAX_BURST.toLong(), maxOf(1L, rate / 10)).toInt()
}

internal class Bucket(var rate: Long) {
    var tokens = capacity(rate).toDouble()
    var last = System.nanoTime()
    var generation = 0L

    fun refill(now: Long) {
        if (now > last) {
            tokens = min(capacity(rate).toDouble(), tokens + (now - last) / 1e9 * rate)
            last = now
        }
    }

    fun setRate(newRate: Long, now: Long) {
        if (rate == newRate) return
        refill(now)
        rate = newRate
        tokens = min(tokens, capacity(newRate).toDouble())
        generation++
    }
}

internal class Peer(val bucket: Bucket) {
    var active = 0
    var lastUsed = System.nanoTime()
}

internal class DirectionState {

    val lock = ReentrantLock()
    val changed = lock.newCondition()
    val total = Bucket(0)
    val peers = HashMap<String, Peer>()
    var perIp = 0L
    var lastSweep = System.nanoTime()

    fun update(perIp: Long, total: Long) {
        lock.lock()
        try {
            if (this.perIp == perIp && this.total.rate == total) return
            val now = System.nanoTime()
            this.total.setRate(total, now)
            this.perIp = perIp
            for (peer in peers.values) peer.bucket.setRate(perIp, now)
            changed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun open(remoteAddr: String): Transfer {
        lock.lock()
        try {
            val now = System.nanoTime()
            if (now - lastSweep >= SWEEP_INTERVAL_NANOS) {
                val it = peers.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next().value
                    if (entry.active == 0 && now - entry.lastUsed > IDLE_TTL_NANOS) it.remove()
                }
                lastSweep = now
            }
            val key = peerKey(remoteAddr)
            val peer = peers.getOrPut(key) {
                Peer(Bucket(perIp).apply { tokens = capacity(perIp).toDouble() })
            }
            peer.active++
            peer.lastUsed = now
            return Transfer(this, peer)
        } finally {
            lock.unlock()
        }
    }
}

/**
 * 一次传输的令牌入口。必须用完 `close()`：既减活跃计数，也阻止后续 `acquire` 继续阻塞。
 */
class Transfer internal constructor(
    private val state: DirectionState,
    private val peer: Peer,
) : RateLimiter, AutoCloseable {

    private val closed = AtomicBoolean(false)

    /** 取够 [bytes] 个令牌再返回；每块不超过 32 KiB，与 PC 的 chunk 上限一致 */
    override fun acquire(bytes: Int) {
        if (bytes <= 0 || closed.get()) return
        var left = bytes
        while (left > 0) {
            left -= take(min(left, CHUNK_SIZE))
        }
    }

    private fun take(want: Int): Int {
        state.lock.lock()
        try {
            while (true) {
                if (closed.get()) return want // 已收尾：不再等，让上层尽快感知断连
                val now = System.nanoTime()
                var n = min(want, CHUNK_SIZE)
                val buckets = arrayOf(peer.bucket, state.total)
                for (b in buckets) {
                    b.refill(now)
                    if (b.rate != 0L) n = min(n, capacity(b.rate))
                }
                if (n <= 0) n = 1
                var waitNanos = 0L
                for (b in buckets) {
                    if (b.rate != 0L && b.tokens < n.toDouble()) {
                        val delay = ceil((n - b.tokens) / b.rate * 1e9).toLong()
                        if (delay > waitNanos) waitNanos = delay
                    }
                }
                if (waitNanos <= 0) {
                    for (b in buckets) if (b.rate != 0L) b.tokens -= n.toDouble()
                    return n
                }
                // 热更新会 signalAll，避免旧额度下空等到超时
                state.changed.await(waitNanos, TimeUnit.NANOSECONDS)
            }
        } finally {
            state.lock.unlock()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        state.lock.lock()
        try {
            peer.active--
            peer.lastUsed = System.nanoTime()
            state.changed.signalAll()
        } finally {
            state.lock.unlock()
        }
    }
}

/** 不接受任何代理头；不同端口与 IPv4 映射形式不能借此获得新额度 */
internal fun peerKey(remoteAddr: String): String {
    if (remoteAddr.isEmpty()) return "unknown"
    var host = remoteAddr
    if (host.startsWith("[")) {
        val end = host.indexOf(']')
        if (end > 0) return host.substring(1, end).lowercase()
    }
    val colon = host.lastIndexOf(':')
    if (colon > 0 && host.indexOf(':') == colon) host = host.substring(0, colon)
    if (host.startsWith("::ffff:")) host = host.substring("::ffff:".length)
    return host.lowercase()
}

private const val CHUNK_SIZE = 32 * 1024
private const val MAX_BURST = 64 * 1024
private const val IDLE_TTL_NANOS = 5L * 60 * 1_000_000_000
private const val SWEEP_INTERVAL_NANOS = 60L * 1_000_000_000
