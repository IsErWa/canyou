package com.iserwa.canyou.api

import com.iserwa.canyou.bandwidth.RateLimiter
import com.iserwa.canyou.net.HttpRequest
import com.iserwa.canyou.net.HttpResponse
import com.iserwa.canyou.net.UrlEncodedForm
import com.iserwa.canyou.share.PathUtil
import com.iserwa.canyou.zip.ZipEntrySpec
import com.iserwa.canyou.zip.ZipStreamWriter
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * `POST /zip`：把当前查看目录下的若干文件/目录实时打包成 zip 写回，照 `internal/share/zip.go`
 * 逐条对齐（参数解析、校验顺序、文案、头部、帧布局都由 A2-5 的 [ZipStreamWriter] 保证）。
 *
 * 契约里容易踩的点：
 * - 只有 POST；`base` 是 zip 命名根（缺省为共享根），`paths` 可重复、可逗号分隔；
 * - 每个目标必须**严格位于 base 之内**（`filepath.Rel` 判据），否则 400「非法路径」；
 * - store 模式整包字节数可精确预估，因此带 `Content-Length`；触及 32 位 zip 边界时
 *   自动降级 deflate（无法预估，只能分块）；
 * - 记账只在校验全部通过后才登记，early-return 的错误分支不产生记录。
 *
 * 与 PC 版的平台差异：路径分隔符按 `/` 处理（Android 是类 Unix）。Windows 的
 * `filepath.Clean` 还把 `\` 当分隔符，这里不模拟 —— 在 Android 上 `\` 只是普通文件名字符。
 */
class ZipApi(
    private val root: File,
    /** 打包模式：true=store（默认），false=deflate；对应 PC 版 `zipStore func() bool` */
    private val storeEnabled: () -> Boolean = { true },
    /** 记账器；null 时零开销、零行为变化（PC 版传 nil recorder 亦如此） */
    private val recorder: TransferTracker? = null,
    /**
     * 条目权限位，写进中央目录的 external attributes。PC 版直接用 `os.FileInfo.Mode().Perm()`，
     * Windows 普通文件是 0666；Android 上 `File` 没有权限位，默认按 0644。
     */
    private val permOf: (File) -> Int = { DEFAULT_PERM },
    private val limiter: RateLimiter? = null,
    /** 生成 zip 文件名用的时钟，可在对拍里固定 */
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun serve(request: HttpRequest, response: HttpResponse) {
        if (request.method != "POST") {
            error(response, 405, "打包下载仅支持 POST")
            return
        }
        val form = try {
            UrlEncodedForm.parse(request)
        } catch (e: UrlEncodedForm.Invalid) {
            error(response, 400, "请求参数解析失败")
            return
        }

        // base：当前查看目录，作为 zip 命名根；缺省为共享根
        val base = resolve(form.value("base"))
        if (base == null || !base.valid) {
            error(response, 400, "非法路径")
            return
        }

        val targets = ArrayList<Resolved>()
        for (field in form.all("paths")) {
            for (piece in field.split(",")) {
                val raw = piece.trim()
                if (raw.isEmpty()) continue
                val target = resolve(raw)
                if (target == null || !target.valid) {
                    error(response, 400, "非法路径")
                    return
                }
                // 目标必须位于 base 之内，避免 zip 条目路径逃逸出当前查看目录
                if (!withinBase(base.parts, target.parts)) {
                    error(response, 400, "非法路径")
                    return
                }
                if (stat(target.file) == null) {
                    error(response, 404, "文件不存在")
                    return
                }
                targets.add(target)
            }
        }
        if (targets.isEmpty()) {
            error(response, 400, "未选择任何文件")
            return
        }

        val entries = collect(base.parts.size, targets)
        var store = storeEnabled()
        var total = 0L
        if (store) {
            val length = ZipStreamWriter.storeLength(entries)
            if (length < 0) {
                store = false // 触及 32 位 zip 边界，帧长无法预估，降级为压缩流式
            } else {
                total = length
            }
        }

        // 记账：登记本次打包（展示名 = zip 文件名 + 原打包描述；清单含相对名/大小/修改时间），
        // store 模式声明的 Content-Length 就是总大小，deflate 模式只有实际下发字节。
        val zipName = "Canyou-" + STAMP.format(Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault())) + ".zip"
        val transfer = recorder?.begin(request, "zip", displayName(zipName, targets), transferFiles(entries), entries.size, total)
        try {
            response.header("Content-Type", "application/octet-stream")
            response.header("Content-Disposition", "attachment; filename=\"$zipName\"")
            if (store) {
                response.header("Content-Length", total.toString())
            }
            // response.body() 在此提交响应头（store 带长度、deflate 走 chunked），随后才写字节
            val sink = transfer?.wrap(response.body()) ?: response.body()
            ZipStreamWriter(sink, limiter).write(entries, store)
        } catch (e: IOException) {
            // zip 头可能已写出，无法再改写响应，仅记录（与 PC 版一致）
            System.err.println("共享服务异常: ${e.message}")
        } catch (e: RuntimeException) {
            System.err.println("共享服务异常: ${e.message}")
        } finally {
            transfer?.complete(request)
        }
    }

    // ---- 路径解析 ----

    /** 一个解析完成的请求路径：磁盘实体 + 相对共享根的各级名字（用于判断 base 与生成条目名） */
    private class Resolved(val file: File, val parts: List<String>) {
        /** 越界（含 `..` 残留）时为 false，对应 `resolveWithinDir` 的 ok */
        var valid: Boolean = true
    }

    /**
     * 对应 `resolveWithinDir(viewDir, raw)`：`path.Clean("/"+raw)` 收敛后拼到 root 下。
     * 绝对路径 Clean 后不会留下 `..`，这里的校验是兜底；Windows 的盘符/UNC 形态同样收敛到 root 内。
     */
    private fun resolve(raw: String?): Resolved? {
        val cleaned = PathUtil.clean("/" + (raw ?: ""))
        val name = cleaned.removePrefix("/")
        val parts = if (name.isEmpty()) emptyList() else name.split("/")
        val resolved = Resolved(
            file = if (parts.isEmpty()) root else File(root, parts.joinToString(File.separator)),
            parts = parts,
        )
        resolved.valid = parts.none { it == ".." }
        return resolved
    }

    /**
     * 目标是否严格位于 base 之内（`filepath.Rel(base, target)` 的判据）：
     * 相等（`"."`）、父级（`".."`）与更外层一律 false。
     */
    private fun withinBase(base: List<String>, target: List<String>): Boolean {
        if (target.size <= base.size) return false
        for (i in base.indices) {
            val same = if (CASE_INSENSITIVE) base[i].equals(target[i], ignoreCase = true) else base[i] == target[i]
            if (!same) return false
        }
        return true
    }

    // ---- 条目收集 ----

    /** 对应 `collectZipEntries`：单文件直接产出条目，目录递归展开，两种遍历都跳过符号链接 */
    private fun collect(baseSize: Int, targets: List<Resolved>): List<ZipEntrySpec> {
        val entries = ArrayList<ZipEntrySpec>()
        for (target in targets) {
            val attrs = stat(target.file) ?: continue
            if (!attrs.isDirectory) {
                entries.add(entry(target, baseSize, attrs))
                continue
            }
            walk(target, baseSize, entries)
        }
        return entries
    }

    private fun walk(dir: Resolved, baseSize: Int, entries: MutableList<ZipEntrySpec>) {
        // Go 的 filepath.Walk 读目录失败即跳过该子树，不中断整次打包
        val children = try {
            dir.file.listFiles()
        } catch (e: RuntimeException) {
            null
        } ?: return
        children.sortWith(NAME_ORDER)
        for (child in children) {
            val attrs = stat(child) ?: continue
            val childResolved = Resolved(child, dir.parts + child.name)
            if (attrs.isDirectory) {
                walk(childResolved, baseSize, entries)
                continue
            }
            if (attrs.isSymbolicLink) continue
            entries.add(entry(childResolved, baseSize, attrs))
        }
    }

    private fun entry(target: Resolved, baseSize: Int, attrs: BasicFileAttributes): ZipEntrySpec =
        ZipEntrySpec(
            name = target.parts.drop(baseSize).joinToString("/"),
            file = target.file,
            size = attrs.size(),
            // UT extra 与 DOS 时间都只到秒；毫秒部分 Go 侧也不会进入 zip 帧
            modifiedUnix = attrs.lastModifiedTime().toMillis() / 1000L,
            perm = permOf(target.file),
        )

    /** `os.Lstat`：不跟随符号链接；NUL/盘符等非法路径在 Windows 上抛运行时异常，按「不存在」处理 */
    private fun stat(file: File): BasicFileAttributes? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    // ---- 记账用的展示信息 ----

    /** 对应 `zipDisplayName`：优先单个目标的基名，多目标或取不到时用「打包 N 项」 */
    private fun displayName(zipName: String, targets: List<Resolved>): String {
        var summary = ""
        if (targets.size == 1) {
            val base = PathUtil.fileBase(targets[0].file.path)
            if (base.isNotEmpty() && base != "." && base != File.separator) summary = base
        }
        if (summary.isEmpty()) summary = "打包 ${targets.size} 项"
        return "$zipName ($summary)"
    }

    /** 对应 `zipEntryFiles`：相对名、原始大小、修改时间（RFC3339Nano，零时间给空串） */
    private fun transferFiles(entries: List<ZipEntrySpec>): List<TransferFile> {
        if (entries.isEmpty()) return emptyList()
        return entries.map { entry ->
            TransferFile(
                name = entry.name,
                size = entry.size,
                modified = if (entry.modifiedUnix == 0L) "" else GoTime.rfc3339Nano(entry.modifiedUnix * 1000L),
            )
        }
    }

    // ---- 错误 ----

    /** Go 的 `http.Error`：纯文本一行 + nosniff + 真实 Content-Length（这些分支都还没写过头） */
    private fun error(response: HttpResponse, status: Int, text: String) {
        response.status = status
        response.header("Content-Type", "text/plain; charset=utf-8")
        response.header("X-Content-Type-Options", "nosniff")
        val body = PathUtil.errorBody(text)
        response.header("Content-Length", body.size.toString())
        response.write(body)
    }

    private companion object {
        /** 0o644：Android 普通文件的常见权限（PC 在 Windows 下是 0666，对拍时由调用方注入） */
        const val DEFAULT_PERM = 0x1A4

        /** Windows 的 `filepath.Rel` 用 `EqualFold` 比较路径元素，其余平台按字节比较 */
        val CASE_INSENSITIVE = File.separatorChar == '\\'

        /** Go 的 `time.Now().Format("20060102-150405")` */
        val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

        /**
         * 目录条目按名字的 **UTF-8 字节序** 排序：Go 的 `sort.Strings` 走字节比较，
         * 与 Java 的 UTF-16 码元序在 emoji 这类辅助平面字符上结论不同（A2-7 对拍覆盖）。
         */
        val NAME_ORDER = Comparator<File> { a, b -> compareBytes(a.name, b.name) }

        fun compareBytes(a: String, b: String): Int {
            val x = a.toByteArray(StandardCharsets.UTF_8)
            val y = b.toByteArray(StandardCharsets.UTF_8)
            val common = minOf(x.size, y.size)
            for (i in 0 until common) {
                val diff = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
                if (diff != 0) return diff
            }
            return x.size - y.size
        }
    }
}
