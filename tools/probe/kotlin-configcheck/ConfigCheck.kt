// 配置的对拍探针：读 goconfig 生成的步骤清单，把同一串步骤交给 Kotlin 的
// `AppConfigStore` + `AppConfigJson` + `parseBandwidthRate` + `hashAccessPassword`，
// 打印与 Go oracle 完全相同的文本，由 scripts/check-config.ps1 逐行比对。
//
// 左侧的 `%AppData%/Canyou/config.json` 在这里对应「给定目录下的 Canyou/config.json」：
// PC 自己拼路径，安卓侧由调用方给，语义（缺失回退默认、写盘前校验、两个空格缩进）不变。
package probe

import com.iserwa.canyou.bandwidth.BandwidthLimits
import com.iserwa.canyou.config.AppConfig
import com.iserwa.canyou.config.AppConfigStore
import com.iserwa.canyou.config.ZIP_MODE_STORE
import com.iserwa.canyou.config.formatBandwidthRate
import com.iserwa.canyou.config.hashAccessPassword
import com.iserwa.canyou.config.parseBandwidthRate
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.system.exitProcess

private class ConfigProbe(private val out: PrintStream, private val root: File) {

    private var caseNo = 0

    fun printf(format: String, vararg args: Any?) {
        out.print(String.format(format, *args))
        out.flush()
    }

    fun caseDir(): File {
        caseNo += 1
        return File(root, "case$caseNo")
    }

    fun load(encoded: String) {
        val dir = caseDir()
        val file = File(dir, "Canyou/config.json")
        if (encoded != "-") {
            dir.mkdirs()
            file.parentFile?.mkdirs()
            file.writeBytes(unb64Bytes(encoded))
        }
        printConfig(AppConfigStore(file).load())
    }

    fun save(encoded: String) {
        val dir = caseDir()
        dir.mkdirs()
        val file = File(dir, "Canyou/config.json")
        var config = AppConfig(port = AppConfig.DEFAULT_PORT, zipMode = ZIP_MODE_STORE)
        for (pair in splitSpec(String(unb64Bytes(encoded), StandardCharsets.UTF_8))) {
            val at = pair.indexOf('=')
            val key = if (at < 0) pair else pair.substring(0, at)
            val value = if (at < 0) "" else pair.substring(at + 1)
            config = when (key) {
                "dir" -> config.copy(directory = value)
                "upload" -> config.copy(uploadDirectory = value)
                "port" -> config.copy(port = value)
                "ip" -> config.copy(selectedIp = value)
                "hash" -> config.copy(passwordHash = value)
                "pass" -> config.copy(password = value)
                "zip" -> config.copy(zipMode = value)
                "bw" -> config.copy(bandwidth = parseLimits(value))
                else -> config
            }
        }
        val failure = try {
            AppConfigStore(file).save(config)
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        if (failure != null) {
            printf("save err ${dash(b64(failure))}\n")
        } else {
            printf("save ok ${dash(b64(String(file.readBytes(), StandardCharsets.UTF_8)))}\n")
        }
        printf("file ${file.isFile}\n")
        if (failure == null) printConfig(AppConfigStore(file).load())
    }

    fun rate(encoded: String) {
        val text = String(unb64Bytes(encoded), StandardCharsets.UTF_8)
        val result = try {
            "ok " + parseBandwidthRate(text)
        } catch (e: IllegalStateException) {
            "err " + dash(b64(e.message ?: ""))
        }
        printf("rate $result\n")
    }

    fun format(value: Long) {
        printf("fmt ${dash(b64(formatBandwidthRate(value)))}\n")
    }

    fun hash(encoded: String) {
        val plain = String(unb64Bytes(encoded), StandardCharsets.UTF_8)
        printf("hash ${dash(b64(hashAccessPassword(plain)))}\n")
    }

    private fun printConfig(config: AppConfig) {
        printf(
            "cfg bw %d,%d,%d,%d dir %s upload %s port %s ip %s hash %s pass %s zip %s\n",
            config.bandwidth.perIpUpload, config.bandwidth.perIpDownload,
            config.bandwidth.totalUpload, config.bandwidth.totalDownload,
            dash(b64(config.directory)), dash(b64(config.uploadDirectory)), dash(b64(config.port)),
            dash(b64(config.selectedIp)), dash(b64(config.passwordHash)), dash(b64(config.password)),
            dash(b64(config.zipMode)),
        )
    }
}

fun main(args: Array<String>) {
    val cases = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/configcases.txt")
    if (!cases.isFile) {
        System.err.println("找不到步骤清单: $cases")
        exitProcess(2)
    }
    // 直接写 UTF-8 文件：CJK 路径若经控制台编码往返会与 Go 侧对不上（K-29）
    val sink = if (args.size > 1) PrintStream(FileOutputStream(args[1]), false, "UTF-8") else System.out
    val root = File(System.getProperty("java.io.tmpdir"), "canyou-configcheck")
    if (root.isDirectory) root.deleteRecursively()
    root.mkdirs()

    val probe = ConfigProbe(sink, root)
    for (line in cases.readLines(StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue
        probe.printf("# $line\n")
        val fields = line.split("\t")
        try {
            when (fields[0]) {
                "load" -> probe.load(fields[1])
                "save" -> probe.save(fields[1])
                "rate" -> probe.rate(fields[1])
                "fmt" -> probe.format(fields[1].toLong())
                "hash" -> probe.hash(fields[1])
                else -> probe.printf("fatal 未知步骤 ${fields[0]}\n")
            }
        } catch (e: Exception) {
            probe.printf("fatal ${fields[0]} ${e.message}\n")
        }
    }
    sink.flush()
}

// ---- 辅助 ----

private fun splitSpec(text: String): List<String> =
    if (text.isEmpty()) emptyList() else text.split(";")

private fun parseLimits(text: String): BandwidthLimits {
    val parts = text.split(",")
    val values = LongArray(4)
    for (i in 0 until minOf(4, parts.size)) values[i] = parts[i].toLong()
    return BandwidthLimits(values[0], values[1], values[2], values[3])
}

private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

private fun unb64Bytes(text: String): ByteArray =
    if (text.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)

private fun dash(text: String): String = if (text.isEmpty()) "-" else text
