package android.webkit

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri

fun interface ValueCallback<T> {
    fun onReceiveValue(value: T?)
}

/** JS 桥方法的标记注解（真实实现由 WebView 按名字反射调用） */
annotation class JavascriptInterface

fun interface DownloadListener {
    fun onDownloadStart(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
    )
}

interface WebResourceRequest {
    val url: Uri
}

class WebSettings {
    var javaScriptEnabled: Boolean = false
    var domStorageEnabled: Boolean = false
    var useWideViewPort: Boolean = false
    var loadWithOverviewMode: Boolean = false
    var mediaPlaybackRequiresUserGesture: Boolean = true
}

open class WebViewClient {
    open fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) = Unit

    open fun onPageFinished(view: WebView?, url: String?) = Unit

    open fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
}

open class WebChromeClient {

    class FileChooserParams {
        fun createIntent(): Intent? = null

        companion object {
            fun parseResult(requestCode: Int, data: Intent?): Array<Uri>? = null
        }
    }

    open fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean = false
}

open class WebView(context: android.content.Context?) : android.view.ViewGroup(context) {
    val settings: WebSettings = WebSettings()
    var webViewClient: WebViewClient = WebViewClient()
    var webChromeClient: WebChromeClient = WebChromeClient()

    fun setDownloadListener(listener: DownloadListener?) = Unit

    fun addJavascriptInterface(obj: Any?, name: String) = Unit

    fun loadUrl(url: String) = Unit

    fun evaluateJavascript(script: String, callback: ValueCallback<String>?) = Unit

    fun canGoBack(): Boolean = false

    fun goBack() = Unit

    fun destroy() = Unit
}
