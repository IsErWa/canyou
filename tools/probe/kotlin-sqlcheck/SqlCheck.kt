// A2-10 的建库/迁移与下载记录建表对拍探针（Kotlin 侧）。
//
// 桌面 JVM 跑不了 android.database.sqlite，所以这里用一个「录制会话」把 SqliteSchema.initialize
// 与 SqliteDownloadDb 发出去的每条 SQL 记下来，并在内存模型上算出这些语句应有的结果；
// tools/probe/pysql/sqlcheck.py 再把同一批语句打到真实 SQLite 上复核（脚本 check-sql.ps1）。
// 两个引擎对同一批语句的结果必须一致：内存模型负责验证分支逻辑，SQLite 负责验证 SQL 本身。
//
// 用法：java probe.SqlCheckKt <steps.txt> <dump.txt>
package probe

import com.iserwa.canyou.store.DownloadRecord
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.MemoryDownloadDb
import com.iserwa.canyou.store.SqlSession
import com.iserwa.canyou.store.SqliteDownloadDb
import com.iserwa.canyou.store.SqliteSchema
import java.io.File
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.Base64

private const val NUL = "\u0003"
private const val CELL = "\u0001"
private const val ROW = "\u0002"

/** 早期没有 CHECK 约束时的 settings 表；用来复现「保留条数被写坏」 */
private const val SETTINGS_SEED = "CREATE TABLE settings (id INTEGER PRIMARY KEY, retention INTEGER NOT NULL)"

private class Col(val name: String, val type: String, val notNull: Boolean, val dflt: String?, val pk: Int)

private class Table(
    val name: String,
    val cols: MutableList<Col>,
    val withoutRowId: Boolean,
    val rows: MutableList<MutableList<String?>>,
)

fun main(args: Array<String>) {
    val steps = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/sqlsteps.txt")
    val dump = File(if (args.size > 1) args[1] else "tools/probe/out/a0/kotlin-sql.txt")
    dump.parentFile?.mkdirs()

    PrintStream(File(steps.absolutePath), "UTF-8").use { recorder ->
        PrintStream(File(dump.absolutePath), "UTF-8").use { snapshots ->
            runAll(recorder, snapshots)
        }
    }
}

private fun runAll(recorder: PrintStream, snapshots: PrintStream) {
    // 1) 全新库
    scenario("fresh", recorder, snapshots) { session ->
        SqliteSchema.initialize(session)
    }

    // 2) 旧版门禁表（did 作主键、无 id/color/theme），聊天库还是空的
    scenario("legacy", recorder, snapshots) { session ->
        session.seedLegacyDevices(listOf("did-a" to "2023-11-14T22:13:21Z", "did-b" to "2023-11-14T22:13:22Z"))
        SqliteSchema.initialize(session)
    }

    // 3) 中间态：门禁表已有 id 主键，但缺 color/theme
    scenario("partial", recorder, snapshots) { session ->
        session.seedDeviceTableWithID(listOf("did-c" to "2023-11-14T22:13:23Z"))
        SqliteSchema.initialize(session)
    }

    // 4) 版本比本实现新：必须拒绝，且不改库
    scenario("newer", recorder, snapshots) { session ->
        session.seedUserVersion(SqliteSchema.CHAT_VERSION + 1)
        SqliteSchema.initialize(session)
    }

    // 5) 保留条数设置损坏：报错且不裁剪（早期 settings 表没有 CHECK，值被写坏）
    scenario("corrupt", recorder, snapshots) { session ->
        session.seedChat(SqliteSchema.CHAT_VERSION, retention = 0, settingsChecked = false)
        SqliteSchema.initialize(session)
    }

    // 6) 保留条数裁剪：与 Go 的 pruneChatMessages 同义，留 id 最大的 N 条
    scenario("prune", recorder, snapshots) { session ->
        session.seedChat(SqliteSchema.CHAT_VERSION, retention = 2, messages = 5)
        SqliteSchema.initialize(session)
    }

    // 7) 二次打开：建表语句全部幂等
    scenario("again", recorder, snapshots) { session ->
        SqliteSchema.initialize(session)
        SqliteSchema.initialize(session)
    }

    // 8) 下载记录落到 SQLite：与内存实现逐条比对，并把最终表内容写进快照
    scenario("downloads", recorder, snapshots) { session ->
        SqliteSchema.initialize(session)
        val sqlite = DownloadStore(SqliteDownloadDb(session))
        val memory = DownloadStore(MemoryDownloadDb())
        val steps = listOf<(DownloadStore) -> String?>(
            { store ->
                val started = store.start("did-a", DownloadRecord(kind = "file", name = "a.txt", total = 5, started = "t1"))
                store.finish("did-a", started.id, "t2", 5, 5, "done")
                null
            },
            { store ->
                val started = store.start("did-a", DownloadRecord(kind = "preview", name = "v.mp4", total = 900, started = "t3"))
                store.finish("did-a", started.id, "t4", 900, 900, "done")
                null
            },
            { store ->
                val started = store.start("did-a", DownloadRecord(kind = "preview", name = "v.mp4", total = 900, started = "t5"))
                store.finish("did-a", started.id, "t6", 900, 900, "done")
                null
            },
            { store ->
                val started = store.start("did-a", DownloadRecord(kind = "zip", name = "b.zip", started = "t7"))
                store.finish("did-a", started.id, "t8", 10, 10, "aborted")
                null
            },
            { store ->
                store.setRetention("did-a", 3)
                null
            },
            { store -> "retention=" + store.retention("did-a") },
            { store ->
                val started = store.start("did-a", DownloadRecord(kind = "file", name = "c.txt", started = "t9"))
                store.finish("did-a", started.id, "t10", 1, 1, "done")
                null
            },
            { store -> "load=" + store.load("did-a", 0).joinToString(";") { describe(it) } },
            { store -> "delete=" + store.delete("did-a", listOf(1L, 2L, 0L)) },
            { store -> "load=" + store.load("did-a", 0).joinToString(";") { describe(it) } },
            { store ->
                store.append("did-b", DownloadRecord(kind = "preview", name = "x.mp4", count = 1, total = 10, bytes = 10, started = "t1", ended = "t1", status = "done"))
                null
            },
            { store -> "b=" + store.load("did-b", 0).joinToString(";") { describe(it) } },
            { store -> "clear=" + store.clear("did-b") },
            { store -> "b=" + store.load("did-b", 0).size },
        )
        for ((index, step) in steps.withIndex()) {
            val expected = step(memory)
            val actual = step(sqlite)
            if (expected != actual) {
                throw IllegalStateException("第 $index 步 Sqlite 与 Memory 不一致：memory=$expected sqlite=$actual")
            }
        }
        recorder.println("[check] Sqlite 下载记录与 Memory 实现一致")
    }
}

private fun describe(record: DownloadRecord): String =
    "${record.id}|${record.kind}|${record.name}|${record.count}|${record.total}|${record.bytes}|${record.status}|" +
        record.files.joinToString(",") { "${it.name}:${it.size}" }

private fun scenario(name: String, recorder: PrintStream, snapshots: PrintStream, body: (RecordingSession) -> Unit) {
    recorder.println("=== $name")
    snapshots.println("=== $name")
    val session = RecordingSession(recorder)
    try {
        body(session)
        recorder.println("R\t-")
        snapshots.println("R\t-")
    } catch (e: Exception) {
        val message = e.message ?: ""
        recorder.println("R\t${b64(message)}")
        snapshots.println("R\t${b64(message)}")
    }
    for (line in session.dump()) snapshots.println(line)
}

/** 录制会话：把每条语句写进 [recorder]，同时在内存模型上算出结果 */
private class RecordingSession(private val recorder: PrintStream) : SqlSession {

    private val tables = LinkedHashMap<String, Table>()
    private var userVersion = 0

    override fun exec(sql: String, args: List<String?>) {
        recorder.println("E\t${b64(sql)}${argsText(args)}")
        apply(sql, args)
    }

    override fun query(sql: String, args: List<String?>, columns: Int): List<Array<String?>> {
        val rows = answer(sql, args)
        val canonical = rows.joinToString(ROW) { row -> row.joinToString(CELL) { it ?: NUL } }
        recorder.println("Q\t${b64(sql)}${argsText(args)}\t${b64(canonical)}")
        return rows
    }

    override fun <T> transaction(block: () -> T): T {
        recorder.println("B")
        val snapshot = tables.mapValues { (_, table) ->
            Table(
                table.name,
                table.cols.toMutableList(),
                table.withoutRowId,
                table.rows.map { it.toMutableList() }.toMutableList(),
            )
        }
        val version = userVersion
        val result = try {
            block()
        } catch (e: Throwable) {
            tables.clear()
            tables.putAll(snapshot)
            userVersion = version
            recorder.println("A")
            throw e
        }
        recorder.println("K")
        return result
    }

    override fun close() {
        recorder.println("C")
    }

    // ---- 种子（只写快照给 Python，Kotlin 侧直接改模型）----

    fun seedUserVersion(version: Int) {
        userVersion = version
        recorder.println("S\t${b64("PRAGMA user_version=$version")}")
    }

    fun seedChat(version: Int, retention: Int, messages: Int = 0, settingsChecked: Boolean = true) {
        recorder.println("S\t${b64("PRAGMA user_version=$version")}")
        userVersion = version
        create("messages", messageColumns(), false)
        recorder.println("S\t${b64(SqliteSchema.CREATE_MESSAGES)}")
        for (i in 1..messages) {
            val at = "2023-11-14T22:13:2${i}Z"
            insertRow("messages", listOf("$i", "c$i", "n$i", "127.0.0.1", at, "b$i"))
            recorder.println(
                "S\t${b64("INSERT INTO messages(id,client_id,name,ip,sent_at,body) VALUES($i,'c$i','n$i','127.0.0.1','$at','b$i')")}",
            )
        }
        create("settings", settingsColumns(), false)
        recorder.println("S\t${b64(if (settingsChecked) SqliteSchema.CREATE_SETTINGS else SETTINGS_SEED)}")
        insertRow("settings", listOf("1", retention.toString()))
        recorder.println("S\t${b64("INSERT INTO settings(id,retention) VALUES(1,$retention)")}")
    }

    fun seedLegacyDevices(rows: List<Pair<String, String>>) {
        val sql = "CREATE TABLE allowed_devices (did TEXT PRIMARY KEY, name TEXT NOT NULL, authorized_at TEXT NOT NULL)"
        recorder.println("S\t${b64(sql)}")
        tables["allowed_devices"] = Table(
            "allowed_devices",
            mutableListOf(
                Col("did", "TEXT", false, null, 1),
                Col("name", "TEXT", true, null, 0),
                Col("authorized_at", "TEXT", true, null, 0),
            ),
            false,
            rows.map { mutableListOf<String?>(it.first, "", it.second) }.toMutableList(),
        )
        for ((did, at) in rows) {
            recorder.println("S\t${b64("INSERT INTO allowed_devices(did, name, authorized_at) VALUES('$did', '', '$at')")}")
        }
    }

    fun seedDeviceTableWithID(rows: List<Pair<String, String>>) {
        recorder.println("S\t${b64(SqliteSchema.CREATE_DEVICES)}")
        create("allowed_devices", deviceColumns(), false)
        for ((did, at) in rows) {
            insertRow("allowed_devices", listOf(null, did, "", at))
            recorder.println("S\t${b64("INSERT INTO allowed_devices(did, name, authorized_at) VALUES('$did', '', '$at')")}")
        }
    }

    // ---- 表模型 ----

    private fun messageColumns() = mutableListOf(
        Col("id", "INTEGER", false, null, 1),
        Col("client_id", "TEXT", true, null, 0),
        Col("name", "TEXT", true, null, 0),
        Col("ip", "TEXT", true, null, 0),
        Col("sent_at", "TEXT", true, null, 0),
        Col("body", "TEXT", true, null, 0),
    )

    private fun settingsColumns() = mutableListOf(
        Col("id", "INTEGER", false, null, 1),
        Col("retention", "INTEGER", true, null, 0),
    )

    /** 默认值按 `pragma_table_info` 的原文写（`DEFAULT ''` 就是两个单引号），两侧才能逐字比对 */
    private fun deviceColumns() = mutableListOf(
        Col("id", "INTEGER", false, null, 1),
        Col("did", "TEXT", true, null, 0),
        Col("name", "TEXT", true, "''", 0),
        Col("authorized_at", "TEXT", true, null, 0),
    )

    private fun create(name: String, cols: MutableList<Col>, withoutRowId: Boolean) {
        if (tables.containsKey(name)) throw IllegalStateException("表已存在: $name")
        tables[name] = Table(name, cols, withoutRowId, ArrayList())
    }

    private fun insertRow(name: String, values: List<String?>) {
        val table = tables[name] ?: throw IllegalStateException("表不存在: $name")
        val row = values.toMutableList()
        // INTEGER PRIMARY KEY 留空就是自增行号（SQLite 的 rowid 别名），不显式算出来两边对不上
        val pk = table.cols.indexOfFirst { it.pk != 0 && it.type == "INTEGER" }
        if (pk >= 0 && row[pk] == null) {
            row[pk] = ((table.rows.mapNotNull { it[pk]?.toLongOrNull() }.maxOrNull() ?: 0L) + 1).toString()
        }
        table.rows.add(row)
    }

    /** [dflt] 是 `pragma_table_info` 里的原文，[value] 是存量行实际填充的值（去掉了引号） */
    private fun addColumn(name: String, col: Col, value: String) {
        val table = tables[name] ?: throw IllegalStateException("表不存在: $name")
        table.cols.add(col)
        for (row in table.rows) row.add(value)
    }

    private fun apply(sql: String, args: List<String?>) {
        when (sql) {
            SqliteSchema.CREATE_MESSAGES -> create("messages", messageColumns(), false)
            SqliteSchema.CREATE_SETTINGS -> create("settings", settingsColumns(), false)
            SqliteSchema.INSERT_SETTINGS -> insertRow("settings", listOf("1", SqliteSchema.DEFAULT_RETENTION.toString()))
            SqliteSchema.CREATE_DEVICES -> if (!tables.containsKey("allowed_devices")) {
                create("allowed_devices", deviceColumns(), false)
            }

            SqliteSchema.RENAME_DEVICES_LEGACY -> {
                val table = tables.remove("allowed_devices") ?: throw IllegalStateException("表不存在: allowed_devices")
                tables["allowed_devices_legacy"] = Table("allowed_devices_legacy", table.cols, table.withoutRowId, table.rows)
            }

            SqliteSchema.CREATE_DEVICES_NEW -> create("allowed_devices", deviceColumns(), false)
            SqliteSchema.COPY_DEVICES_LEGACY -> {
                val legacy = tables["allowed_devices_legacy"] ?: throw IllegalStateException("表不存在: allowed_devices_legacy")
                for (row in legacy.rows) insertRow("allowed_devices", listOf(null, row[0], "", row[2]))
            }

            SqliteSchema.DROP_DEVICES_LEGACY -> tables.remove("allowed_devices_legacy")
            SqliteSchema.ADD_DEVICE_COLOR ->
                addColumn("allowed_devices", Col("color", "INTEGER", true, "-1", 0), "-1")

            SqliteSchema.ADD_DEVICE_THEME ->
                addColumn("allowed_devices", Col("theme", "TEXT", true, "'system'", 0), "system")
            SqliteSchema.CREATE_DOWNLOAD_KV -> if (!tables.containsKey("download_kv")) {
                create(
                    "download_kv",
                    mutableListOf(
                        Col("did", "TEXT", true, null, 1),
                        Col("key", "TEXT", true, null, 2),
                        Col("value", "TEXT", true, null, 0),
                    ),
                    true,
                )
            }

            SqliteSchema.CREATE_DOWNLOAD_SEQ -> if (!tables.containsKey("download_seq")) {
                create(
                    "download_seq",
                    mutableListOf(Col("did", "TEXT", true, null, 1), Col("value", "INTEGER", true, null, 0)),
                    true,
                )
            }

            SqliteDownloadDb.INSURE_SEQ -> if (seqRow(args[0]!!) == null) insertRow("download_seq", listOf(args[0], "0"))

            SqliteDownloadDb.BUMP_SEQ -> {
                val table = tables["download_seq"] ?: throw IllegalStateException("表不存在: download_seq")
                for (row in table.rows) if (row[0] == args[0]) row[1] = ((row[1] ?: "0").toLong() + 1).toString()
            }

            SqliteDownloadDb.PUT -> {
                val table = tables["download_kv"] ?: throw IllegalStateException("表不存在: download_kv")
                val found = table.rows.firstOrNull { it[0] == args[0] && it[1] == args[1] }
                if (found == null) insertRow("download_kv", listOf(args[0], args[1], args[2])) else found[2] = args[2]
            }

            SqliteDownloadDb.DELETE_ONE -> {
                val table = tables["download_kv"] ?: throw IllegalStateException("表不存在: download_kv")
                table.rows.removeAll { it[0] == args[0] && it[1] == args[1] }
            }

            else -> when {
                sql.startsWith("PRAGMA user_version=") -> userVersion = sql.substringAfter('=').trim().toInt()
                sql.startsWith("PRAGMA busy_timeout=") -> Unit
                sql.startsWith("DELETE FROM messages WHERE id NOT IN") -> {
                    // pruneSql 把 limit 写进子查询的末尾：… LIMIT 200)
                    val limit = sql.substringAfterLast("LIMIT ").trim().trimEnd(')').toInt()
                    val table = tables["messages"] ?: throw IllegalStateException("表不存在: messages")
                    if (table.rows.size > limit) {
                        val keep = table.rows.sortedByDescending { (it[0] ?: "0").toLong() }.take(limit)
                        table.rows.clear()
                        table.rows.addAll(keep)
                    }
                }

                else -> throw IllegalStateException("录制会话未覆盖 SQL: $sql")
            }
        }
    }

    private fun answer(sql: String, args: List<String?>): List<Array<String?>> {
        return when (sql) {
            "PRAGMA user_version" -> listOf(arrayOf(userVersion.toString()))
            "SELECT retention FROM settings WHERE id=1" -> {
                val table = tables["settings"] ?: return emptyList()
                val limit = table.cols.indexOfFirst { it.name == "retention" }
                table.rows.filter { it[0] == "1" }.map { arrayOf(it[limit]) }
            }

            SqliteDownloadDb.EXISTS_KV -> {
                val table = tables["download_kv"] ?: return emptyList()
                if (table.rows.any { it[0] == args[0] }) listOf(arrayOf("1")) else emptyList()
            }

            SqliteDownloadDb.EXISTS_SEQ -> if (seqRow(args[0]!!) == null) emptyList() else listOf(arrayOf("1"))
            SqliteDownloadDb.READ_SEQ -> {
                val row = seqRow(args[0]!!) ?: return emptyList()
                listOf(arrayOf(row[1]))
            }

            SqliteDownloadDb.GET -> {
                val table = tables["download_kv"] ?: return emptyList()
                table.rows.filter { it[0] == args[0] && it[1] == args[1] }.map { arrayOf(it[2]) }
            }

            SqliteDownloadDb.ENTRIES -> {
                val table = tables["download_kv"] ?: return emptyList()
                table.rows.filter { it[0] == args[0] }.sortedBy { it[1] }.map { arrayOf(it[1], it[2]) }
            }

            SqliteDownloadDb.NAMES -> {
                val names = sortedSetOf<String>()
                tables["download_kv"]?.rows?.forEach { names.add(it[0]!!) }
                tables["download_seq"]?.rows?.forEach { names.add(it[0]!!) }
                names.map { arrayOf<String?>(it) }
            }

            else -> {
                val match = COLUMN_QUERY.find(sql) ?: throw IllegalStateException("录制会话未覆盖 SQL: $sql")
                val table = tables[match.groupValues[1]] ?: return listOf(arrayOf("0"))
                listOf(arrayOf(if (table.cols.any { it.name == match.groupValues[2] }) "1" else "0"))
            }
        }
    }

    private fun seqRow(did: String): MutableList<String?>? =
        tables["download_seq"]?.rows?.firstOrNull { it[0] == did }

    // ---- 快照 ----

    fun dump(): List<String> {
        val lines = ArrayList<String>()
        lines.add("V\t$userVersion")
        for (name in tables.keys.sorted()) {
            val table = tables[name]!!
            val cols = table.cols.joinToString(";") { "${it.name}|${it.type}|${if (it.notNull) 1 else 0}|${it.dflt ?: "-"}|${it.pk}" }
            lines.add("T\t$name\t${if (table.withoutRowId) 1 else 0}\t$cols")
            val rows = table.rows.map { row -> row.joinToString(CELL) { it ?: NUL } }.sorted()
            for (row in rows) lines.add("R\t$name\t$row")
        }
        return lines
    }

    companion object {
        private val COLUMN_QUERY = Regex("""pragma_table_info\('(\w+)'\) WHERE name='(\w+)'""")
    }
}

private fun argsText(args: List<String?>): String = args.joinToString("") { "\t${if (it == null) "-" else b64(it)}" }

private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
