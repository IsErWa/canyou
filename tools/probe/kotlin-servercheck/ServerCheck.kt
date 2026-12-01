// A3-1 服务的冒烟检查：用 `ShareServer` 装配真服务（真 HttpServer、真前端资产、真 zip/upload/list），
// 再用 `java.net.http.HttpClient` 打一遍关键路径。
//
// 它验证的是「装配」而不是「语义」：语义已由 A2-* 的逐行对拍锁住，这里只确认
// 路由顺序、门禁包裹、记账与限速的配对、页面壳与静态资源在同一条链路上都通。
package probe

import com.iserwa.canyou.api.DirectoryAssets
import com.iserwa.canyou.app.ShareServer
import com.iserwa.canyou.config.hashAccessPassword
import com.iserwa.canyou.store.DownloadStore
import com.iserwa.canyou.store.MemoryDeviceStore
import com.iserwa.canyou.store.MemoryDownloadDb
import com.iserwa.canyou.store.MemoryMessageStore
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import kotlin.system.exitProcess

private const val DID = "0123456789abcdef"

private var failures = 0

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (!ok) failures++
    println((if (ok) "check ok: " else "check FAIL: ") + name + if (detail.isEmpty()) "" else " | " + detail)
}

fun main(args: Array<String>) {
    val root = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/servercheck")
    if (root.exists() && !root.deleteRecursively()) {
        System.err.println("清理工作目录失败: $root")
        exitProcess(2)
    }
    val view = File(root, "view").apply { mkdirs() }
    val upload = File(root, "upload").apply { mkdirs() }
    val temp = File(root, "tmp").apply { mkdirs() }

    // 夹具：根文件、子目录、中文名与非 ASCII 内容
    File(view, "a.txt").writeText("hello", StandardCharsets.UTF_8)
    File(view, "中文 名.txt").writeText("内容", StandardCharsets.UTF_8)
    File(view, "sub").mkdirs()
    File(view, "sub/b.bin").writeBytes(ByteArray(1000) { (it % 251).toByte() })

    val favicon = File("internal/assets/favicon-128x128.ico")
    check("favicon 夹具存在", favicon.isFile, favicon.path)

    val devices = MemoryDeviceStore()
    val downloads = DownloadStore(MemoryDownloadDb())
    val messages = MemoryMessageStore(devices = devices)

    val server = ShareServer(
        viewDir = view,
        uploadDir = upload,
        tempDir = temp,
        version = "2.0.0",
        downloads = downloads,
        devices = devices,
        messages = messages,
        assets = DirectoryAssets(File("internal/webui")),
        favicon = favicon.readBytes(),
    )

    try {
        server.start(0)
        val base = "http://127.0.0.1:${server.port}"
        println("server ${server.port}")

        // ---- 目录页 / 静态资源 ----
        var response = get(base + "/")
        check("GET / 200", response.statusCode() == 200, response.statusCode().toString())
        check("GET / text/html", header(response, "content-type").orEmpty().startsWith("text/html; charset=utf-8"), header(response, "content-type").orEmpty())
        check("GET / no-store", header(response, "cache-control") == "no-store")
        check("GET / 是单页壳", text(response).contains("Canyou") && text(response).contains("<style>"))
        check("GET / 内联注入无外链", !text(response).contains("<link rel=\"stylesheet\"") && !text(response).contains("<script src="))

        response = get(base + "/favicon.ico")
        check("GET /favicon.ico 200", response.statusCode() == 200)
        check("GET /favicon.ico image/x-icon", header(response, "content-type") == "image/x-icon")
        check("GET /favicon.ico max-age", header(response, "cache-control") == "max-age=86400")
        check("GET /favicon.ico 非空", response.body().isNotEmpty(), response.body().size.toString())

        // ---- 目录接口 ----
        response = postJson(base + "/api/list", "{\"path\":\"\"}")
        check("POST /api/list 200", response.statusCode() == 200)
        check("POST /api/list 列出根文件", text(response).contains("a.txt") && text(response).contains("sub"), text(response).take(80))

        response = postJson(base + "/api/list", "{\"path\":\"/sub\"}")
        check("POST /api/list 子目录", response.statusCode() == 200 && text(response).contains("b.bin"), text(response).take(80))

        // ---- 单文件：整份 / HEAD / Range ----
        response = get(base + "/a.txt?did=$DID&cy=download")
        check("GET /a.txt 200", response.statusCode() == 200)
        check("GET /a.txt 实体", String(response.body(), StandardCharsets.UTF_8) == "hello")
        check("GET /a.txt Content-Length", header(response, "content-length") == "5", header(response, "content-length").orEmpty())

        response = request("HEAD", base + "/a.txt", null, null)
        check("HEAD /a.txt 200 无实体", response.statusCode() == 200 && response.body().isEmpty(), response.body().size.toString())

        response = request("GET", base + "/a.txt", null, "bytes=1-3")
        check("GET /a.txt Range 206", response.statusCode() == 206 && String(response.body(), StandardCharsets.UTF_8) == "ell", response.statusCode().toString())
        check("GET /a.txt Content-Range", header(response, "content-range") == "bytes 1-3/5", header(response, "content-range").orEmpty())

        // Go 的 share.handler 先判 isDirectoryPath 再进文件服务，所以目录不带斜杠也直接出页面壳（不重定向）
        response = get(base + "/sub")
        check("GET /sub 也是目录页", response.statusCode() == 200 && text(response).contains("Canyou"), response.statusCode().toString())
        check("GET /sub no-store", header(response, "cache-control") == "no-store", header(response, "cache-control").orEmpty())

        response = get(base + "/missing.txt")
        check("GET 缺失文件 404", response.statusCode() == 404)

        // ---- 打包（store：Content-Length 必须等于实际字节） ----
        response = postForm(base + "/zip?did=$DID", "paths=a.txt&base=&did=$DID")
        check("POST /zip 200", response.statusCode() == 200, response.statusCode().toString())
        check("POST /zip octet-stream", header(response, "content-type") == "application/octet-stream")
        val declared = header(response, "content-length")?.toLongOrNull() ?: -1
        check("POST /zip store 长度等于实体", declared == response.body().size.toLong(), "$declared vs ${response.body().size}")
        check("POST /zip PK 头", response.body().size > 4 && response.body()[0] == 'P'.code.toByte() && response.body()[1] == 'K'.code.toByte())

        // ---- 上传 ----
        response = postMultipart(base + "/upload?did=$DID", "f1.txt", "uploaded".toByteArray(StandardCharsets.UTF_8))
        // 字段名必须是 Go 的 MultipartForm.File["file"] 对应的 "file"（写成 files 会落 400 未选择任何文件）
        check("POST /upload 200", response.statusCode() == 200, response.statusCode().toString() + " " + text(response).take(120))
        check("POST /upload 落盘", File(upload, "f1.txt").isFile && File(upload, "f1.txt").readText() == "uploaded")

        // ---- 下载记录 ----
        // 归属设备只认 X-Device-ID 头与 ?did=，请求体里的 did 不参与（didOf 同源）
        response = postJson(base + "/api/downloads?did=$DID", "{}")
        check("POST /api/downloads 200", response.statusCode() == 200, response.statusCode().toString() + " " + text(response).take(120))
        check("POST /api/downloads 记录了下载", text(response).contains("\"file\"") && text(response).contains("a.txt"), text(response).take(160))
        check("POST /api/downloads 记录了上传后的 zip", text(response).contains("\"zip\""), text(response).take(160))

        // ---- 门禁：设密码后未授权导航改投密码页，解锁后放行 ----
        server.setPasswordHash(hashAccessPassword("secret"))
        response = get(base + "/", mapOf("Accept" to "text/html"))
        check("设密码后 GET / 出密码页", response.statusCode() == 200 && text(response).contains("/gate/unlock"), response.statusCode().toString())
        response = postJson(base + "/api/list", "{\"path\":\"\"}")
        check("未授权接口 403", response.statusCode() == 403, response.statusCode().toString())

        response = postJson(base + "/gate/check", "{\"did\":\"$DID\"}")
        check("check 未登记 allowed=false", text(response).contains("\"allowed\":false"), text(response).take(120))

        response = postJson(base + "/gate/unlock", "{\"did\":\"$DID\",\"password\":\"secret\",\"name\":\"测试机\"}")
        check("unlock 正确密码 200", response.statusCode() == 200 && text(response).contains("\"allowed\":true"), text(response).take(120))
        // 授权名会按 IP 尾号去重追加后缀（device.WithIPTail），这里只断言已登记且带前缀
        check("unlock 写入门禁名单", devices.allowedIds().contains(DID) && (devices.info(DID)?.name.orEmpty().startsWith("测试机")), devices.info(DID)?.name.orEmpty())

        response = get(base + "/?did=$DID")
        check("已授权 GET / 回到目录页", response.statusCode() == 200 && text(response).contains("Canyou"), response.statusCode().toString())

        response = postJson(base + "/gate/unlock", "{\"did\":\"$DID\",\"password\":\"wrong\"}")
        check("密码错 403", response.statusCode() == 403, response.statusCode().toString())

        // ---- 热更新 ----
        server.setZipMode("deflate")
        response = postForm(base + "/zip?did=$DID", "paths=a.txt&base=&did=$DID")
        check("deflate 模式 200", response.statusCode() == 200, response.statusCode().toString() + " " + text(response).take(120))
        check("deflate 无 Content-Length", header(response, "content-length") == null, response.headers().map().toString())
        server.setZipMode("store")
        check("zip 模式可回到 store", server.zipIsStore())

        check("限速校验拒绝负值", server.setBandwidthLimits(com.iserwa.canyou.bandwidth.BandwidthLimits(-1, 0, 0, 0)) != null)
        check("限速热更新通过", server.setBandwidthLimits(com.iserwa.canyou.bandwidth.BandwidthLimits.defaults()) == null)
    } finally {
        server.stop()
    }

    check("stop 后状态为未运行", !server.isRunning())
    check("stop 后端口已释放", canBind(server.port), server.port.toString())

    if (failures != 0) {
        println("服务冒烟失败: $failures 项")
        exitProcess(1)
    }
    println("服务冒烟通过")
}

// ---- HTTP 辅助 ----

private val client: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(5))
    .version(HttpClient.Version.HTTP_1_1)
    .build()

private fun request(
    method: String,
    url: String,
    body: ByteArray?,
    range: String? = null,
    contentType: String? = null,
): HttpResponse<ByteArray> {
    val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
    if (range != null) builder.header("Range", range)
    if (contentType != null) builder.header("Content-Type", contentType)
    builder.method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
}

private fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResponse<ByteArray> {
    val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).GET()
    for ((name, value) in headers) builder.header(name, value)
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
}

private fun postJson(url: String, json: String): HttpResponse<ByteArray> =
    request("POST", url, json.toByteArray(StandardCharsets.UTF_8), contentType = "application/json")

private fun postForm(url: String, form: String): HttpResponse<ByteArray> =
    request("POST", url, form.toByteArray(StandardCharsets.UTF_8), contentType = "application/x-www-form-urlencoded")

private fun postMultipart(url: String, name: String, data: ByteArray): HttpResponse<ByteArray> {
    val boundary = "----probeBoundary0123456789"
    val head = ("--$boundary\r\n" +
        "Content-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\n" +
        "Content-Type: application/octet-stream\r\n\r\n").toByteArray(StandardCharsets.UTF_8)
    val tail = "\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)
    val body = ByteArray(head.size + data.size + tail.size)
    head.copyInto(body, 0)
    data.copyInto(body, head.size)
    tail.copyInto(body, head.size + data.size)
    return request("POST", url, body, contentType = "multipart/form-data; boundary=$boundary")
}

private fun header(response: HttpResponse<ByteArray>, name: String): String? =
    response.headers().firstValue(name).orElse(null)

private fun text(response: HttpResponse<ByteArray>): String = String(response.body(), StandardCharsets.UTF_8)

private fun canBind(port: Int): Boolean = try {
    java.net.ServerSocket().use { it.reuseAddress = true; it.bind(java.net.InetSocketAddress("0.0.0.0", port)) }
    true
} catch (e: Exception) {
    false
}
