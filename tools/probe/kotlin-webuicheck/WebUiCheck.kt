// 页面壳渲染的对拍探针：读 `gowebui` 生成的用例清单，用 `IndexRenderer` 渲染，
// 报告格式与 Go 侧完全一致（`# 用例行` + `<kind> <id> len <n> sha256 <hex>`），
// HTML 产物写到脚本给的目录，由脚本再逐字节比对两边文件。
package probe

import com.iserwa.canyou.api.DirectoryAssets
import com.iserwa.canyou.api.FilesData
import com.iserwa.canyou.api.IndexRenderer
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.system.exitProcess

private fun printf(out: PrintStream, format: String, vararg args: Any?) {
    out.print(String.format(format, *args))
    out.flush()
}

fun main(args: Array<String>) {
    if (args.size < 3) {
        System.err.println("用法: WebUiCheckKt <用例清单> <报告> <HTML 目录> [资源根]")
        exitProcess(2)
    }
    val cases = File(args[0])
    if (!cases.isFile) {
        System.err.println("找不到用例清单: $cases")
        exitProcess(2)
    }
    val out = PrintStream(FileOutputStream(args[1]), false, "UTF-8")
    val htmlDir = File(args[2])
    if (htmlDir.exists() && !htmlDir.deleteRecursively()) {
        System.err.println("清理产物目录失败: $htmlDir")
        exitProcess(2)
    }
    if (!htmlDir.mkdirs()) {
        System.err.println("创建产物目录失败: $htmlDir")
        exitProcess(2)
    }
    val root = File(if (args.size > 3) args[3] else "internal/webui")

    val renderer: IndexRenderer
    try {
        renderer = IndexRenderer(DirectoryAssets(root))
    } catch (e: Exception) {
        System.err.println("加载前端资源失败: ${e.message}")
        exitProcess(2)
    }

    var index = 0
    for (line in cases.readLines(StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue
        index++
        val id = index.toString()
        val fields = line.split("\t")
        fun field(at: Int): String = if (at < fields.size) fields[at] else ""
        printf(out, "# %s\n", line)
        val body: ByteArray? = try {
            when (fields[0]) {
                "files" -> renderer.renderFiles(
                    FilesData(
                        canUpload = field(1) == "1",
                        canChat = field(2) == "1",
                        clientIP = unb64(field(3)),
                        version = unb64(field(4)),
                    ),
                )

                "gate" -> renderer.renderGate(unb64(field(1)), unb64(field(2)))
                else -> null
            }
        } catch (e: Exception) {
            printf(out, "%s %s err %s\n", fields[0], id, b64(e.message ?: e.toString()))
            continue
        }
        if (body == null) {
            printf(out, "fatal 未知步骤 %s\n", fields[0])
            continue
        }
        val file = File(htmlDir, "$id.html")
        file.writeBytes(body)
        printf(out, "%s %s len %d sha256 %s\n", fields[0], id, body.size, sha256Hex(body))
    }
    out.flush()
    out.close()
}

private fun sha256Hex(data: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(data)
    val text = StringBuilder(digest.size * 2)
    for (byte in digest) text.append(String.format("%02x", byte.toInt() and 0xFF))
    return text.toString()
}

private fun b64(text: String): String =
    if (text.isEmpty()) "" else Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

private fun unb64(text: String): String =
    if (text.isEmpty()) "" else String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8)
