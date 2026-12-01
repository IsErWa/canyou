package androidx.browser.customtabs

import android.app.Activity
import android.net.Uri

/** A3-4 第 5 条：新标签页预览交给系统 Custom Tabs */
class CustomTabsIntent private constructor() {

    fun launchUrl(context: Activity, uri: Uri) = Unit

    class Builder {
        fun build(): CustomTabsIntent = CustomTabsIntent()
    }
}
