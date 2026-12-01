package com.iserwa.canyou.store

import java.util.Base64

/**
 * A2-10：[DownloadDb] 的 SQLite 实现，把 [DownloadStore] 依赖的「有序键值桶 + Sequence」
 * 原样落成两张表，业务规则一条都不搬过来。
 *
 * 键是 8 字节大端 id（以及 `!retention` 这种非数字键），落库时编码成**十六进制文本**：
 * 十六进制是按 nibble 单调映射，等长时字典序等价于字节序，前缀关系也一样，因此
 * `ORDER BY key`（`WITHOUT ROWID` 表按主键 BINARY 排序）与 bbolt 的游标顺序完全相同，
 * 而 `rawQuery` 只接受文本绑定参数。值同样不可见，用 Base64 存文本。
 *
 * 这里不做任何缓存：语义层每次都要真实键值，缓存只会制造两份真相。
 */
class SqliteDownloadDb(private val session: SqlSession) : DownloadDb {

    override fun bucket(did: String): DownloadBucket? {
        if (session.query(EXISTS_KV, listOf(did)).isNotEmpty()) return SqliteBucket(session, did)
        if (session.query(EXISTS_SEQ, listOf(did)).isNotEmpty()) return SqliteBucket(session, did)
        return null
    }

    override fun open(did: String): DownloadBucket {
        // 等价 bbolt 的 CreateBucketIfNotExists：先把 Sequence 行建出来，桶就算存在
        session.exec(INSURE_SEQ, listOf(did))
        return SqliteBucket(session, did)
    }

    override fun bucketNames(): List<String> = session.query(NAMES).mapNotNull { it[0] }

    private class SqliteBucket(private val session: SqlSession, private val did: String) : DownloadBucket {

        override fun nextSequence(): Long = session.transaction {
            session.exec(BUMP_SEQ, listOf(did))
            session.query(READ_SEQ, listOf(did)).firstOrNull()?.get(0)?.toLongOrNull() ?: 0L
        }

        override fun get(key: ByteArray): ByteArray? {
            val row = session.query(GET, listOf(did, hexKey(key))).firstOrNull() ?: return null
            return decodeValue(row[0])
        }

        override fun put(key: ByteArray, value: ByteArray) {
            session.exec(PUT, listOf(did, hexKey(key), encodeValue(value)))
        }

        override fun delete(key: ByteArray) {
            session.exec(DELETE_ONE, listOf(did, hexKey(key)))
        }

        override fun entries(): List<Pair<ByteArray, ByteArray>> =
            session.query(ENTRIES, listOf(did), 2).map { row ->
                val key = unhexKey(row[0] ?: "")
                val value = decodeValue(row[1])
                key to value
            }
    }

    companion object {

        const val EXISTS_KV = "SELECT 1 FROM download_kv WHERE did=? LIMIT 1"
        const val EXISTS_SEQ = "SELECT 1 FROM download_seq WHERE did=? LIMIT 1"
        const val INSURE_SEQ = "INSERT OR IGNORE INTO download_seq(did, value) VALUES(?, 0)"
        const val BUMP_SEQ = "UPDATE download_seq SET value=value+1 WHERE did=?"
        const val READ_SEQ = "SELECT value FROM download_seq WHERE did=?"
        const val GET = "SELECT value FROM download_kv WHERE did=? AND key=?"
        const val PUT = "INSERT OR REPLACE INTO download_kv(did, key, value) VALUES(?, ?, ?)"
        const val DELETE_ONE = "DELETE FROM download_kv WHERE did=? AND key=?"
        const val ENTRIES = "SELECT key, value FROM download_kv WHERE did=? ORDER BY key"
        const val NAMES = "SELECT did FROM download_kv UNION SELECT did FROM download_seq ORDER BY did"

        private const val HEX = "0123456789abcdef"

        /** 逐字节高位在前的小写十六进制：字典序与无符号字节序一致 */
        fun hexKey(key: ByteArray): String {
            val out = StringBuilder(key.size * 2)
            for (b in key) {
                val value = b.toInt() and 0xff
                out.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
            }
            return out.toString()
        }

        fun unhexKey(text: String): ByteArray {
            val out = ByteArray(text.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(text[i * 2], 16)
                val lo = Character.digit(text[i * 2 + 1], 16)
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        fun encodeValue(value: ByteArray): String = Base64.getEncoder().encodeToString(value)

        fun decodeValue(text: String?): ByteArray =
            if (text.isNullOrEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)
    }
}
