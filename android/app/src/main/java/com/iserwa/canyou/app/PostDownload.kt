package com.iserwa.canyou.app

import java.io.File

/**
 * A3-4 第 4 条桥接的 POST 分支（模拟器实测暴露的问题，K-63）。
 *
 * `files.js` 的打包下载是 `POST /zip` 表单：浏览器把 POST 响应当成下载保存，但 WebView 不落盘
 * POST 响应 —— 它只把 URL 交给 `DownloadListener`，`DownloadManager` 再用 GET 重放一次，服务端
 * 按契约回 `405 打包下载仅支持 POST`（下载记录照记，文件却永远不出现）。所以 Android 侧用 JS 桥
 * 接管这一次提交：注入脚本把 `form.submit()`（仅 action 路径为 `/zip`）改走原生，原生发同一个
 * POST 请求、流式写进公共下载目录。
 *
 * 这里只放「能脱离 Activity 验证的判定」：提交地址是否站内、落盘重名规则。
 */
object PostDownload {

    /**
     * 注入到页面里的拦截脚本。没有桥（PC 浏览器）时整段是空操作，前端行为与 PC 完全一致。
     * 表单字段按 `encodeURIComponent` 拼成 `application/x-www-form-urlencoded`，与浏览器提交同形。
     */
    fun bridgeScript(): String = """
        (function(){
          if(!window.CanyouNative||!window.CanyouNative.postDownload)return;
          var submit=HTMLFormElement.prototype.submit;
          HTMLFormElement.prototype.submit=function(){
            try{
              var action=this.getAttribute('action')||'';
              if(action.indexOf('/zip')>=0){
                var body=[],els=this.elements;
                for(var i=0;i<els.length;i++){
                  var el=els[i];
                  if(el&&el.name){body.push(encodeURIComponent(el.name)+'='+encodeURIComponent(el.value==null?'':el.value));}
                }
                window.CanyouNative.postDownload(action,body.join('&'));
                return;
              }
            }catch(e){}
            return submit.apply(this,arguments);
          };
        })();
    """.trimIndent()

    /**
     * 把页面给的 action（`/zip?did=…`）拼成完整地址。只接受**路径恰为 `/zip`** 的站内提交：
     * 注入脚本是整页生效的，不能让它变成任意的 POST 出口。
     */
    fun targetUrl(origin: String, action: String): String {
        val path = action.substringBefore('#')
        val pathOnly = path.substringBefore('?')
        if (pathOnly != "/zip") return ""
        return origin.trimEnd('/') + path
    }

    /** 重名时在主名后追加 `(1)(2)…`，与上传落盘的 `uniqueFilePath` 同形（含 `.bashrc` 这类点文件） */
    fun uniqueFile(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val ext = if (dot >= 0) name.substring(dot) else ""
        val stem = if (dot >= 0) name.substring(0, dot) else name
        var index = 1
        while (true) {
            val candidate = File(dir, "$stem($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }
}
