package com.iserwa.canyou.app

import android.app.Activity
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import com.iserwa.canyou.config.AppConfig
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A3-4：App 内的浏览器，同样的前端代码跑在 WebView 里。
 *
 * 八条桥接逐条落实（对应 PLAN §6.4）：
 * 1. `localStorage` 预置 did —— [onPageStarted] + [onPageFinished] 兜底；
 * 2. 不强制深色 —— 不调用任何 force-dark/algorithmic-darkening API；窗口主题挂 `Theme.Canyou.Workspace`
 *    （`android:Theme.DeviceDefault.DayNight`），WebView 才会把系统的深浅色报给页面里的
 *    `prefers-color-scheme`，页面自己的「浅色/深色/跟随系统」才三项都能用（K-65）；
 * 3. `<input type="file">` —— 通过 `onShowFileChooser` 走系统的「打开文件」；
 * 4. 下载 —— GET 链接交给系统 DownloadManager（带 `X-Device-ID`）；打包下载是 POST 表单，
 *    WebView 无法落盘 POST 响应，改由 [Bridge] 接管（见 [PostDownload]）；
 * 5. 新标签页预览（PDF/HTML/文本）—— 交给 Custom Tabs；
 * 6. 返回键 —— 先关页面里的浮层/面板，再回退历史；
 * 7. 首次进入就有 did —— 同第 1 条，先注入再重载兜底；
 * 8. 地址固定 `http://127.0.0.1:端口`，不接受外部 URL。
 */
class WorkspaceActivity : Activity() {

    companion object {
        const val EXTRA_URL = "url"
        private const val REQ_FILE = 201
        private const val CHANNEL_DOWNLOAD = "canyou.download"
    }

    private lateinit var web: WebView

    /** 工作区地址的源：`http://127.0.0.1:端口`。原生 POST 下载只能打回这个源 */
    private lateinit var origin: String

    /** 打包下载走独立线程池：WebView 的 JS 桥不能占用主线程 */
    private val downloads = Executors.newFixedThreadPool(2)

    private val notifySeq = AtomicInteger(1000)

    private var pendingFile: ValueCallback<Array<Uri>>? = null

    private var did: String = ""

    /** 记录注过 did 的地址，避免 `onPageFinished` 反向校验造成 reload 循环 */
    private val injected = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        did = SelfIdentity.loadOrCreate(this)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty().ifEmpty {
            "http://127.0.0.1:${AppConfig.DEFAULT_PORT}"
        }
        origin = originOf(url)
        web = WebView(this)
        setContentView(web)
        // 第 4 条桥接：打包下载是 POST 表单，WebView 只会交出 URL，交给原生补完
        web.addJavascriptInterface(Bridge(), "CanyouNative")
        ensureChannel()
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { downloadUrl, _, contentDisposition, _, _ ->
            download(downloadUrl, contentDisposition)
        }
        web.loadUrl(url)
    }

    override fun onDestroy() {
        pendingFile?.onReceiveValue(null)
        pendingFile = null
        downloads.shutdownNow()
        web.destroy()
        super.onDestroy()
    }

    private fun originOf(url: String): String {
        // 只要端口：工作区的地址固定是本机 `127.0.0.1`（K-59），路径一律丢掉
        val rest = url.substringAfter("://", url)
        val hostPort = rest.substringBefore('/').substringBefore('?')
        val port = hostPort.substringAfter(':', "").toIntOrNull() ?: AppConfig.DEFAULT_PORT
        return "http://127.0.0.1:$port"
    }

    // ---- 第 1/7 条：did 注入 ----

    private inner class Client : WebViewClient() {

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (view == null || url == null) return
            // identity.js 只在「自己没有合法值」时才落盘，所以必须在它的脚本执行之前写进去；
            // 打包下载的拦截脚本同理，必须赶在 files.js 调 form.submit() 之前装好；
            // `a.blank` 的点击拦截也要早于用户第一次点 PDF（K-69）
            view.evaluateJavascript(
                didScript(setDID = true) + ";" + PostDownload.bridgeScript() + ";" + BrowserLinks.clickScript(),
                null,
            )
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (view == null || url == null) return
            if (injected.add(url)) {
                // 兜底：万一 onPageStarted 的执行时机被页面抢先，这里补一次；一致就不重载
                view.evaluateJavascript(didScript(setDID = false), null)
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val target = request?.url?.toString() ?: return false
            // 第 8 条：本机服务的页面留在 WebView；其余一律交出去，避免 WebView 变成通用浏览器
            if (!PreviewRouting.isLocalService(target)) {
                openExternally(target)
                return true
            }
            // 第 5 条：PDF/HTML/文本类预览 WebView 渲染不了，走 Custom Tabs
            if (PreviewRouting.opensInBrowser(target)) {
                openExternally(target)
                return true
            }
            return false
        }
    }

    /**
     * `setDID = true` 直接写；`false` 只做「不一致才补写并重载」，用于 onPageFinished 兜底。
     *
     * 模拟器实测（K-60）：`onPageStarted` 的注入与 `identity.js` 抢同一个时机，输了的时候
     * `identity.js` 会先按指纹算出一个值写进 `localStorage` 并缓存在 `window.CANYOU_DID`，
     * 门禁页拿着这个指纹去问 `/gate/check` 只会拿到未授权，而后续补写只改 `localStorage`
     * 不重载的话，内存里的旧值永远不会更新，页面就卡在密码页。所以两个位置都要比。
     */
    private fun didScript(setDID: Boolean): String {
        val key = "canyou.device.id"
        return if (setDID) {
            "(function(){try{localStorage.setItem('$key','$did');window.CANYOU_DID='$did'}catch(e){}})()"
        } else {
            "(function(){try{var v=localStorage.getItem('$key');" +
                "if(v!=='$did'||window.CANYOU_DID!=='$did'){localStorage.setItem('$key','$did');location.reload()}}catch(e){}})()"
        }
    }

    // ---- 第 3 条：文件选择 ----

    private inner class Chrome : WebChromeClient() {
        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?,
        ): Boolean {
            pendingFile?.onReceiveValue(null)
            pendingFile = filePathCallback
            val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(intent, REQ_FILE)
            return true
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_FILE) return
        val callback = pendingFile
        pendingFile = null
        callback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
    }

    // ---- 第 4 条：下载 ----

    private fun download(url: String, contentDisposition: String?) {
        val name = DownloadNaming.fileName(contentDisposition, url)
        try {
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .addRequestHeader("X-Device-ID", did)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, "已加入下载：$name", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "下载失败", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 第 4 条桥接的 POST 分支：页面里的 `form.submit()`（仅路径 `/zip`）走这里。
     * 方法与字段名由注入脚本约定，改一处必须同步 [PostDownload.bridgeScript]。
     */
    private inner class Bridge {

        @JavascriptInterface
        fun postDownload(action: String, body: String) {
            val target = PostDownload.targetUrl(origin, action)
            if (target.isEmpty()) return
            downloads.execute { fetchPost(target, body) }
        }

        /**
         * 第 5 条：`a.blank`（PDF/HTML/文本）在 WebView 里根本加载不出来，页面把点击交过来。
         * JS 桥跑在 JavaBridge 线程，没有 Looper，`Toast`/`startActivity` 必须回主线程（K-69）。
         */
        @JavascriptInterface
        fun openExternal(url: String) {
            runOnUiThread { openExternally(url) }
        }
    }

    /** 发同一个 POST、流式落盘到公共下载目录；进度放在独立通知里（DownloadManager 也能看到下载） */
    private fun fetchPost(url: String, body: String) {
        var conn: HttpURLConnection? = null
        var notifyId = 0
        var target: File? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("X-Device-ID", did)
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code != 200) {
                toast("打包下载失败（HTTP $code）")
                return
            }
            val name = DownloadNaming.fileName(conn.getHeaderField("Content-Disposition"), url)
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val file = PostDownload.uniqueFile(dir, name)
            target = file
            val total = conn.contentLengthLong
            notifyId = notifySeq.incrementAndGet()
            showProgress(notifyId, file.name, total, 0L)
            conn.inputStream.use { input ->
                FileOutputStream(file).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    var reported = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                        if (total > 0 && written - reported >= 512 * 1024) {
                            reported = written
                            showProgress(notifyId, file.name, total, written)
                        }
                    }
                }
            }
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), null, null)
            finishNotify(notifyId, file.name)
            toast("已保存到下载目录：${file.name}")
        } catch (e: Exception) {
            if (notifyId != 0) cancelNotify(notifyId)
            // 写坏一半的包不能留着冒充成品
            target?.delete()
            if (e !is InterruptedException) toast(e.message ?: "打包下载失败")
        } finally {
            conn?.disconnect()
        }
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannel() {
        notificationManager().createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOAD, "下载", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun showProgress(id: Int, name: String, total: Long, written: Long) {
        val manager = notificationManager()
        val builder = Notification.Builder(this, CHANNEL_DOWNLOAD)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(name)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (total > 0) {
            val percent = (written * 100 / total).toInt()
            builder.setContentText("正在下载 $percent%").setProgress(100, percent, false)
        } else {
            builder.setContentText("正在下载…").setProgress(0, 0, true)
        }
        manager.notify(id, builder.build())
    }

    private fun finishNotify(id: Int, name: String) {
        notificationManager().notify(
            id,
            Notification.Builder(this, CHANNEL_DOWNLOAD)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(name)
                .setContentText("已保存到下载目录")
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun cancelNotify(id: Int) {
        notificationManager().cancel(id)
    }

    private fun toast(message: String) {
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    // ---- 第 5 条：外部打开 ----

    private fun openExternally(url: String) {
        try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                CustomTabsIntent.Builder().build().launchUrl(this, Uri.parse(url))
                return
            }
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开链接：$url", Toast.LENGTH_LONG).show()
        }
    }

    // ---- 第 6 条：返回键 ----

    override fun onBackPressed() {
        // 先问页面：有没有打开的 dialog 或浮层面板？有就关掉，没有再走 WebView 历史
        val script = "(function(){try{" +
            "var d=document.querySelector('dialog[open]');if(d&&d.close){d.close();return 'dialog';}" +
            "if(window.canyouLayout&&document.body.classList.contains('panel-open')){window.canyouLayout.close();return 'panel';}" +
            "}catch(e){}return '';})()"
        web.evaluateJavascript(script) { result ->
            when {
                result.orEmpty().contains("dialog") || result.orEmpty().contains("panel") -> Unit
                web.canGoBack() -> web.goBack()
                else -> finish()
            }
        }
    }
}
