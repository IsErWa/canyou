package com.iserwa.canyou.app

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import com.iserwa.canyou.config.AppConfig

/**
 * A3-4：App 内的浏览器，同样的前端代码跑在 WebView 里。
 *
 * 八条桥接逐条落实（对应 PLAN §6.4）：
 * 1. `localStorage` 预置 did —— [onPageStarted] + [onPageFinished] 兜底；
 * 2. 不强制深色 —— 主题给 Light，也不调用任何 force-dark/algorithmic-darkening API；
 * 3. `<input type="file">` —— 通过 `onShowFileChooser` 走系统的「打开文件」；
 * 4. 下载 —— [DownloadListener] 交给系统 DownloadManager（带 `X-Device-ID`）；
 * 5. 新标签页预览（PDF/HTML/文本）—— 交给 Custom Tabs；
 * 6. 返回键 —— 先关页面里的浮层/面板，再回退历史；
 * 7. 首次进入就有 did —— 同第 1 条，先注入再重载兜底；
 * 8. 地址固定 `http://127.0.0.1:端口`，不接受外部 URL。
 */
class WorkspaceActivity : Activity() {

    companion object {
        const val EXTRA_URL = "url"
        private const val REQ_FILE = 201
    }

    private lateinit var web: WebView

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
        web = WebView(this)
        setContentView(web)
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
        web.destroy()
        super.onDestroy()
    }

    // ---- 第 1/7 条：did 注入 ----

    private inner class Client : WebViewClient() {

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (view == null || url == null) return
            // identity.js 只在「自己没有合法值」时才落盘，所以必须在它的脚本执行之前写进去
            view.evaluateJavascript(didScript(setDID = true), null)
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
