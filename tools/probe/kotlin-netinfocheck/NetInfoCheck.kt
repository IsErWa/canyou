// 局域网地址探测的对拍探针：
// - `preferredIndex` 读 `gonetinfo` 生成的用例清单，与 Go 的 `netinfo.PreferredIPIndex` 逐行比；
// - 扫描过滤表用合成网卡自检（安卓命名），结果打到 stderr（ASCII 以便在任何代码页下可读），
//   脚本只要发现 `selfcheck FAIL` 就判失败。Windows 上 Go 看到的是网卡友好名（`Wi-Fi`），
//   JVM 看到的是设备名（`wlan0`），两边没法逐行比（STATUS.md K-46）。
package probe

import com.iserwa.canyou.net.AdapterFacts
import com.iserwa.canyou.net.LanAddress
import com.iserwa.canyou.net.NetInfo
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.system.exitProcess

private fun printf(out: PrintStream, format: String, vararg args: Any?) {
    out.print(String.format(format, *args))
    out.flush()
}

fun main(args: Array<String>) {
    val cases = File(if (args.isNotEmpty()) args[0] else "tools/probe/out/a0/netinfocases.txt")
    if (!cases.isFile) {
        System.err.println("找不到用例清单: $cases")
        exitProcess(2)
    }
    val out = if (args.size > 1) PrintStream(FileOutputStream(args[1]), false, "UTF-8") else System.out

    val failed = selfChecks()

    // ---- 选中下标 ----
    for (line in cases.readLines(StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue
        val fields = line.split("\t")
        if (fields[0] != "prefer") continue
        printf(out, "# %s\n", line)
        val entries = parseEntries(unb64(fields[1]))
        val preferred = if (fields[2] == "-") "" else unb64(fields[2])
        printf(out, "prefer %d\n", NetInfo.preferredIndex(entries, preferred))
    }
    out.flush()
    if (failed != 0) {
        System.err.println("selfcheck FAIL: $failed 项")
        exitProcess(1)
    }
    System.err.println("selfcheck ok: ${SELF_CHECKS} 项")
}

/** 合成网卡自检：安卓命名下的排除表、优先级与地址过滤（PLAN §6.2 的 netinfo 行） */
private const val SELF_CHECKS = 8

private fun selfChecks(): Int {
    var failed = 0
    fun check(name: String, ok: Boolean) {
        if (!ok) failed++
        System.err.println("selfcheck " + (if (ok) "ok" else "FAIL") + ": " + name)
    }

    val facts = listOf(
        AdapterFacts("wlan0", true, false, listOf("192.168.1.42")),
        AdapterFacts("ap0", true, false, listOf("192.168.43.1")),
        AdapterFacts("swlan0", true, false, listOf("10.0.0.5")),
        AdapterFacts("rndis0", true, false, listOf("192.168.42.129")),
        AdapterFacts("eth9", true, false, listOf("172.20.128.1")),
        AdapterFacts("rmnet_data0", true, false, listOf("10.1.2.3")),
        AdapterFacts("dummy0", true, false, listOf("10.9.9.9")),
        AdapterFacts("ifb0", true, false, listOf("10.9.9.8")),
        AdapterFacts("tun0", true, false, listOf("10.8.0.2")),
        AdapterFacts("p2p0", true, false, listOf("10.9.9.7")),
        AdapterFacts("lo", true, true, listOf("127.0.0.1")),
        AdapterFacts("wlan1", false, false, listOf("10.0.0.6")),
        AdapterFacts("wlan2", true, false, listOf("169.254.7.7", "127.0.0.1", "abc")),
        AdapterFacts("ether", true, false, listOf("10.0.0.9", "10.0.0.10", "10.0.0.2")),
    )
    val scanned = NetInfo({ facts }).scanLANIPv4()
    check("android exclude table", scanned.none { it.adapter in setOf("rmnet_data0", "dummy0", "ifb0", "tun0", "p2p0", "lo", "wlan1", "wlan2") })
    check("link-local and invalid dropped", scanned.none { it.ip.startsWith("169.254.") || it.ip == "abc" })
    check("lan prefix order", scanned.map { it.adapter }.take(4) == listOf("wlan0", "ap0", "swlan0", "rndis0"))
    check("other adapters last", scanned.last().adapter == "eth9")
    check(
        "ip byte order within rank",
        scanned.filter { it.adapter == "ether" }.map { it.ip } == listOf("10.0.0.10", "10.0.0.2", "10.0.0.9"),
    )
    check("empty scan", NetInfo({ emptyList() }).scanLANIPv4().isEmpty())
    check("active network first", NetInfo({ facts }, { setOf("ether") }).scanLANIPv4().first().adapter == "ether")
    check(
        "pc shaped order equals go ip sort",
        NetInfo({ listOf(AdapterFacts("eth-a", true, false, listOf("192.168.1.10", "10.0.0.2")), AdapterFacts("eth-b", true, false, listOf("192.168.1.9"))) })
            .scanLANIPv4().map { it.ip } == listOf("10.0.0.2", "192.168.1.10", "192.168.1.9"),
    )
    return failed
}

private fun parseEntries(text: String): List<LanAddress> {
    if (text.isEmpty()) return emptyList()
    return text.split(",").mapIndexed { index, ip -> LanAddress(ip, "eth$index") }
}

// ---- 辅助 ----

private fun unb64Bytes(text: String): ByteArray =
    if (text.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)

private fun unb64(text: String): String = String(unb64Bytes(text), StandardCharsets.UTF_8)
