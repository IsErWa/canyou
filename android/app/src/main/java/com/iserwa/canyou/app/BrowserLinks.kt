package com.iserwa.canyou.app

/**
 * 第 5 条桥接的落地细节：`files.js` 给 PDF/HTML/文本类预览挂的是 `target="_blank"`。
 *
 * WebView 在 `setSupportMultipleWindows(false)`（默认值）下会把新标签页导航**整条丢掉**：
 * 既不进 `shouldOverrideUrlLoading`，也不在当前窗口加载。模拟器实测（K-69）：点 PDF 文件名
 * 什么都没发生；把 `target` 去掉再点才走到 `openExternally`。所以必须在页面里拦一次点击，
 * 交给原生 `CustomTabsIntent`。
 *
 * 只拦 `a.blank`：媒体预览（`a.preview`）继续在 WebView 浮层里播，下载（`a.dl` / `a[download]`）
 * 继续走 `setDownloadListener`，两边都不动。
 */
object BrowserLinks {

    /** 捕获阶段拦点击；`el.href` 已是绝对地址（服务端链接带 `?did=&cy=preview`） */
    fun clickScript(): String = """
        (function(){
          if(window.__canyouBlankLinks)return;
          window.__canyouBlankLinks=1;
          document.addEventListener('click',function(e){
            var el=e.target;
            while(el&&el!==document.documentElement){
              if(el.tagName==='A'&&el.classList&&el.classList.contains('blank')){
                e.preventDefault();
                try{window.CanyouNative.openExternal(el.href)}catch(err){}
                return;
              }
              el=el.parentNode;
            }
          },true);
        })()
    """.trimIndent()
}
