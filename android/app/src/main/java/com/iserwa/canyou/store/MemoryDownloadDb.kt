package com.iserwa.canyou.store

import java.util.TreeMap

/**
 * 内存版 [DownloadDb]：与 bbolt 同语义的「有序 KV + Sequence」，用于
 * 离线探针与单元测试（Android SQLite 实现属于 A2-10）。
 *
 * 键按无符号字节序排序（bbolt 的 `bytes.Compare`），因此 `!retention` 排在所有
 * 8 字节数字键之后，`recentPreview` / `load` 的倒序扫描行为与 PC 版完全一致。
 */
class MemoryDownloadDb : DownloadDb {

    private val buckets = HashMap<String, MemoryBucket>()

    override fun bucket(did: String): DownloadBucket? = buckets[did]

    override fun open(did: String): DownloadBucket = buckets.getOrPut(did) { MemoryBucket() }

    override fun bucketNames(): List<String> = buckets.keys.toList()

    private class MemoryBucket : DownloadBucket {

        private val rows = TreeMap<ByteArray, ByteArray>(Comparator { a, b -> DownloadStore.compareBytes(a, b) })

        private var sequence = 0L

        override fun nextSequence(): Long = ++sequence

        override fun get(key: ByteArray): ByteArray? = rows[key]

        override fun put(key: ByteArray, value: ByteArray) {
            rows[key.copyOf()] = value.copyOf()
        }

        override fun delete(key: ByteArray) {
            rows.remove(key)
        }

        override fun entries(): List<Pair<ByteArray, ByteArray>> =
            rows.map { (key, value) -> key.copyOf() to value.copyOf() }
    }
}
