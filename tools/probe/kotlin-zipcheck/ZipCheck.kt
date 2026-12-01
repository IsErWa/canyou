//
// A2-5 回归探针：把 A0-1 的夹具重新喂给 android/ 里的 ZipStreamWriter，与 Go 产物做字节级比对。
//
// 与 ZipProbe.java 的差别：那个探针自带一套写帧代码，验证的是「帧布局能不能复刻」；
// 这里跑的是真正要出货的实现（android/app/src/main/java/com/iserwa/canyou/zip/），
// 因此能挡住转写过程中的任何偏差。
//
// 用法：
//   scripts/check-zip.ps1
// 等价手工步骤（输出目录与 A0-1 相同，夹具由 go run ./tools/probe/gozip 生成）：
//   kotlinc tools/probe/kotlin-zipcheck/ZipCheck.kt -cp tools/probe/out/ktcheck \
//       -include-runtime -d tools/probe/out/zipcheck.jar
//   java -jar tools/probe/out/zipcheck.jar tools/probe/out/a0/ref-store.tsv \
//       tools/probe/out/a0/ref-store.zip tools/probe/out/a0/kotlin-store.zip
//
// 覆盖三件事：store 逐字节一致（含长度）、缺文件补零后整包长度不变、deflate 产物可被
// JDK 读回且内容一致。
package probe

import com.iserwa.canyou.zip.ZipEntrySpec
import com.iserwa.canyou.zip.ZipStreamWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.ZipFile

private val failures = ArrayList<String>()

private fun check(ok: Boolean, message: String) {
    if (!ok) failures.add(message)
}

fun main(args: Array<String>) {
    if (args.size < 3) {
        println("用法: ZipCheck <manifest.tsv> <ref.zip> <out.zip>")
        kotlin.system.exitProcess(2)
    }
    val manifest = File(args[0])
    val refZip = File(args[1])
    val outZip = File(args[2])
    val dataDir = File(manifest.parentFile, "data")

    val entries = ArrayList<ZipEntrySpec>()
    var goStoreLen = -1L
    for (line in manifest.readLines(StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue
        if (line.startsWith("#")) {
            for (kv in line.substring(1).trim().split(Regex("\\s+"))) {
                val eq = kv.indexOf('=')
                if (eq > 0 && kv.substring(0, eq) == "storeLen") goStoreLen = kv.substring(eq + 1).toLong()
            }
            continue
        }
        val parts = line.split("\t")
        if (parts.size < 4) throw IllegalArgumentException("清单行字段不足: $line")
        val name = String(Base64.getDecoder().decode(parts[0]), StandardCharsets.UTF_8)
        entries.add(
            ZipEntrySpec(
                name = name,
                file = File(dataDir, name.replace('/', File.separatorChar)),
                size = parts[1].toLong(),
                modifiedUnix = parts[2].toLong(),
                perm = parts[3].toInt(8),
            )
        )
    }
    println("[A2-5] ZipStreamWriter 对齐 Go 产物")
    println("  清单: entries=${entries.size} goStoreLen=$goStoreLen")

    // ---- 1. 长度预估 ----
    val predicted = ZipStreamWriter.storeLength(entries)
    check(predicted == goStoreLen, "store 长度预估不符: kotlin=$predicted go=$goStoreLen")
    println("  长度预估: kotlin=$predicted go=$goStoreLen")

    // ---- 2. store 产物逐字节比对 ----
    val mine = buildStore(entries)
    outZip.writeBytes(mine)
    val ref = refZip.readBytes()
    println("  字节数: kotlin=${mine.size} go=${ref.size}")
    check(mine.size == ref.size, "store 产物长度不符: kotlin=${mine.size} go=${ref.size}")
    if (mine.size == ref.size) {
        var firstDiff = -1
        for (i in mine.indices) {
            if (mine[i] != ref[i]) {
                firstDiff = i
                break
            }
        }
        check(firstDiff < 0, "store 产物在偏移 $firstDiff 处不一致（kotlin=${hex(mine, firstDiff)} go=${hex(ref, firstDiff)}）")
        if (firstDiff < 0) println("  store 产物与 Go 逐字节一致")
    }

    // ---- 3. 缺文件按声明大小补零：整包长度必须不变 ----
    val hole = File(dataDir, "a0-missing-file.bin")
    val padded = entries.mapIndexed { i, e -> if (i == 1) e.copy(file = hole) else e }
    check(!hole.exists(), "补零用例依赖 $hole 不存在")
    val zeros = buildStore(padded)
    check(zeros.size == mine.size, "补零后整包长度变化: ${zeros.size} vs ${mine.size}")
    println("  补零分支: 长度 ${zeros.size}（与正常产物同长=${zeros.size == mine.size}）")

    // ---- 4. deflate：只要求 JDK 能读回，不要求与 Go 字节相同 ----
    val deflated = buildDeflated(entries)
    val deflateZip = File(outZip.parentFile, "kotlin-deflate.zip")
    deflateZip.writeBytes(deflated)
    println("  deflate 产物: ${deflated.size} 字节")
    var count = 0
    ZipFile(deflateZip).use { zf ->
        check(zf.size() == entries.size, "deflate 条目数 ${zf.size()} != ${entries.size}")
        for (entry in entries) {
            val ze = zf.getEntry(entry.name)
            if (ze == null) {
                failures.add("deflate 产物缺少条目 ${entry.name}")
                continue
            }
            val got = zf.getInputStream(ze).readBytes()
            val want = entry.file.readBytes()
            if (!got.contentEquals(want)) failures.add("deflate 解压内容与原文件不一致 ${entry.name}")
            count++
        }
    }
    println("  deflate 回读: $count/${entries.size} 条内容一致")

    // ---- 5. store 产物必须能被 ZipFile（走中央目录）读回 ----
    var storeRead = 0
    ZipFile(outZip).use { zf ->
        check(zf.size() == entries.size, "store 产物 ZipFile 条目数 ${zf.size()} != ${entries.size}")
        for (entry in entries) {
            val ze = zf.getEntry(entry.name)
            if (ze == null || ze.size != entry.size) {
                failures.add("store 产物读不到条目 ${entry.name}")
                continue
            }
            if (!zf.getInputStream(ze).readBytes().contentEquals(entry.file.readBytes())) {
                failures.add("store 产物内容不符 ${entry.name}")
            }
            storeRead++
        }
    }
    println("  store 回读: $storeRead/${entries.size} 条内容一致")

    for (f in failures) println("  失败: $f")
    println(
        if (failures.isEmpty()) "  A2-5 结论: ZipStreamWriter 与 Go 写器逐字节一致，补零与 deflate 分支均可用"
        else "  A2-5 结论: 仍有 ${failures.size} 处问题"
    )
    kotlin.system.exitProcess(if (failures.isEmpty()) 0 else 1)
}

private fun buildStore(entries: List<ZipEntrySpec>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipStreamWriter(out).write(entries, true)
    return out.toByteArray()
}

private fun buildDeflated(entries: List<ZipEntrySpec>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipStreamWriter(out).write(entries, false)
    return out.toByteArray()
}

private fun hex(bytes: ByteArray, at: Int): String {
    if (at < 0 || at >= bytes.size) return "-"
    val end = minOf(bytes.size, at + 4)
    val sb = StringBuilder()
    for (i in at until end) sb.append(String.format("%02x", bytes[i]))
    return sb.toString()
}
