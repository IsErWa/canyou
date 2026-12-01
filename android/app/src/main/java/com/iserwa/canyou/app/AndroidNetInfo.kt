package com.iserwa.canyou.app

import android.content.Context
import android.net.ConnectivityManager
import com.iserwa.canyou.net.LanAddress
import com.iserwa.canyou.net.NetInfo

/**
 * A2-15 的安卓接线：`NetInfo` 本身不依赖 Android（桌面探针注入假网卡），这里只补
 * 「当前活动网络」这一条平台事实 —— 活动网卡排在最前，`wlan/ap/swlan/rndis` 次之。
 *
 * `ConnectivityManager.getLinkProperties` 返回 `wlan0` 这类接口名，与 `NetworkInterface.getName()`
 * 同一套命名，所以能直接喂给 `NetInfo` 的排序。
 */
object AndroidNetInfo {

    fun activeNames(context: Context): Set<String> {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptySet()
        val network = manager.activeNetwork ?: return emptySet()
        val props = manager.getLinkProperties(network) ?: return emptySet()
        val name = props.interfaceName ?: return emptySet()
        return setOf(name)
    }

    /** 扫描失败时抛「扫描网卡失败: …」，与 PC 的文案一致（`NetInfo` 内已包好） */
    fun scan(context: Context): List<LanAddress> =
        NetInfo(activeNames = { activeNames(context) }).scanLANIPv4()
}
