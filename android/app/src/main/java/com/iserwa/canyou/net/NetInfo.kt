package com.iserwa.canyou.net

import com.iserwa.canyou.api.compareUtf8
import java.net.Inet4Address
import java.net.NetworkInterface

/** `netinfo.LANIP`：一个可共享的局域网 IPv4 地址与它所属的网卡名 */
data class LanAddress(val ip: String, val adapter: String)

/** 一张网卡的原始事实；安卓实机由 [systemAdapters] 采集，桌面对拍时用假数据注入 */
data class AdapterFacts(
    val name: String,
    val up: Boolean,
    val loopback: Boolean,
    val ipv4: List<String>,
)

/**
 * A2-15：`internal/netinfo/netinfo.go` 的移植 —— 列出「本机可用于局域网访问」的 IPv4 地址。
 *
 * 与 PC 相同的三条口径原样照抄：
 * - 只收 `up` 且非回环的网卡，且网卡名命中 [VIRTUAL_KEYWORDS] 的整条剔除
 *   （PC 上这些是 Hyper-V/WSL/VPN 的虚拟网卡）；
 * - 只要 IPv4，跳过回环与链路本地（`169.254.*`）；
 * - 结果按 **IP 字符串的 UTF-8 字节序**排序（不是数值序，所以 `10.0.0.9` 排在 `10.0.0.10` 之后），
 *   选中的下标由 [preferredIndex] 决定。
 *
 * 平台差异（PLAN §6.2 明确要求）：安卓再加一层网卡名过滤 [ANDROID_EXCLUDES]
 * （`dummy0`/`ifb*`/`tun*`/`p2p0`/`rmnet*` 是蜂窝、热点桥接与 VPN 的隧道设备），
 * 并让「已知局域网网卡」[LAN_PREFIXES] 排在其它网卡前面 —— 手机同时挂着 Wi-Fi 与热点时，
 * 光按 IP 排序会随机挑到 `ap0`。同一优先级内仍按字节序，所以纯 PC 形状的网卡集合上
 * 顺序与 Go 完全一致。
 */
class NetInfo(
    /** 网卡枚举；抛异常时按 Go 的「扫描网卡失败」文案上抛 */
    private val enumerate: () -> List<AdapterFacts> = ::systemAdapters,
    /** 当前活动网络的网卡名（安卓侧由 `ConnectivityManager` 提供）；命中的排在最前 */
    private val activeNames: () -> Set<String> = { emptySet() },
) {

    /** `netinfo.ScanLANIPv4` */
    fun scanLANIPv4(): List<LanAddress> {
        val facts = try {
            enumerate()
        } catch (e: Exception) {
            throw IllegalStateException("扫描网卡失败: ${e.message}", e)
        }
        val active = activeNames()
        val entries = ArrayList<LanAddress>()
        for (fact in facts) {
            if (!isActiveInterface(fact)) continue
            for (ip in lanIPv4AddressesOf(fact)) entries.add(LanAddress(ip, fact.name))
        }
        entries.sortWith(Comparator { a, b ->
            val byRank = rankOf(a.adapter, active) - rankOf(b.adapter, active)
            if (byRank != 0) byRank else compareUtf8(a.ip, b.ip)
        })
        return entries
    }

    companion object {

        /** `netinfo.virtualAdapterKeywords`：PC 上按名字识别的虚拟网卡 */
        val VIRTUAL_KEYWORDS = listOf(
            "vethernet", "hyper-v", "wsl", "tap", "tunnel",
            "virtual", "vmnet", "loopback", "npcap", "zanata",
        )

        /** 安卓专有的虚拟/蜂窝网卡前缀 */
        val ANDROID_EXCLUDES = listOf("dummy", "ifb", "tun", "p2p", "rmnet")

        /** 安卓上真正承载局域网访问的网卡，按优先顺序排列 */
        val LAN_PREFIXES = listOf("wlan", "ap", "swlan", "rndis")

        /** `netinfo.isActiveInterface`：启用、非回环、名字不像虚拟网卡 */
        fun isActiveInterface(fact: AdapterFacts): Boolean {
            if (!fact.up) return false
            if (fact.loopback) return false
            if (isVirtualAdapterName(fact.name)) return false
            return !isAndroidExcludedName(fact.name)
        }

        /** `netinfo.lanIPv4AddressesOf`：非回环、非链路本地的 IPv4 字面量 */
        fun lanIPv4AddressesOf(fact: AdapterFacts): List<String> {
            val addresses = ArrayList<String>()
            for (ip in fact.ipv4) {
                val parsed = parseIpv4(ip) ?: continue
                if (parsed in 0x7F000000L..0x7FFFFFFFL) continue // 127.0.0.0/8
                if (parsed in 0xA9FE0000L..0xA9FEFFFFL) continue // 169.254.0.0/16
                addresses.add(ip)
            }
            return addresses
        }

        /** `netinfo.isVirtualAdapterName`：小写后按关键字包含判断 */
        fun isVirtualAdapterName(name: String): Boolean {
            val lower = name.lowercase()
            for (keyword in VIRTUAL_KEYWORDS) {
                if (lower.contains(keyword)) return true
            }
            return false
        }

        /** 安卓专有前缀：`dummy0`/`ifb*`/`tun*`/`p2p0`/`rmnet*` */
        fun isAndroidExcludedName(name: String): Boolean {
            val lower = name.lowercase()
            for (prefix in ANDROID_EXCLUDES) {
                if (lower.startsWith(prefix)) return true
            }
            return false
        }

        /** `netinfo.PreferredIPIndex`：原选择仍在就保留，失效回退首项，无地址时取消选择 */
        fun preferredIndex(entries: List<LanAddress>, preferredIP: String): Int {
            for (index in entries.indices) {
                if (entries[index].ip == preferredIP) return index
            }
            return if (entries.isEmpty()) -1 else 0
        }

        /** 网卡优先级：活动网络最前，其次 [LAN_PREFIXES]，其余殿后 */
        private fun rankOf(name: String, active: Set<String>): Int {
            if (name in active) return 0
            val lower = name.lowercase()
            for ((index, prefix) in LAN_PREFIXES.withIndex()) {
                if (lower.startsWith(prefix)) return index + 1
            }
            return LAN_PREFIXES.size + 1
        }

        /** 仅用于回环/链路本地判定的点分十进制解析；非法字面量返回 null（跳过） */
        private fun parseIpv4(text: String): Long? {
            val parts = text.split('.')
            if (parts.size != 4) return null
            var value = 0L
            for (part in parts) {
                if (part.isEmpty() || part.length > 3) return null
                var octet = 0
                for (c in part) {
                    if (c !in '0'..'9') return null
                    octet = octet * 10 + (c - '0')
                }
                if (octet > 255) return null
                value = (value shl 8) or octet.toLong()
            }
            return value
        }

        /** 实机枚举：`NetworkInterface` 在桌面 JVM 与安卓上行为一致 */
        fun systemAdapters(): List<AdapterFacts> {
            val out = ArrayList<AdapterFacts>()
            for (iface in NetworkInterface.getNetworkInterfaces() ?: return out) {
                val loopback = try {
                    iface.isLoopback
                } catch (e: Exception) {
                    true
                }
                val up = try {
                    iface.isUp
                } catch (e: Exception) {
                    false
                }
                val ipv4 = ArrayList<String>()
                for (address in iface.inetAddresses) {
                    if (address is Inet4Address) ipv4.add(address.hostAddress)
                }
                out.add(AdapterFacts(iface.name, up, loopback, ipv4))
            }
            return out
        }
    }
}
