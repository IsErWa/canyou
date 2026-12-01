# 发布构建暂不开启混淆（isMinifyEnabled = false）。
# 若后续开启，需要保留 ZXing 的编码类与 WebView 的 JS 接口：
# -keep class com.google.zxing.** { *; }
# -keepclassmembers class * {
#     @android.webkit.JavascriptInterface <methods>;
# }
