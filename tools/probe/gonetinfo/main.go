// 局域网地址探测（`internal/netinfo`）的 Go oracle。
//
// 只对拍导出的 `netinfo.PreferredIPIndex`：它决定「刷新后选哪个 IP」，是纯函数。
// 扫描本身（`ScanLANIPv4`）在 Windows 上没法跨语言比 —— Go 拿到的是网卡**友好名**
// （`Wi-Fi`），JVM 拿到的是设备名（`wlan0`），过滤表的输入就不同（见 STATUS.md K-46）；
// 安卓上只有 JVM 命名，过滤规则另由 `kotlin-netinfocheck` 的合成网卡自检覆盖。
//
// 用法：go run ./tools/probe/gonetinfo -out <报告> [-cases <清单>]
package main

import (
	"encoding/base64"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"Canyou/internal/netinfo"
)

const caseSep = "\t"

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}

func main() {
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径")
	flag.Parse()

	lines := buildSteps()
	cases := *casesPath
	if cases == "" {
		if *outPath != "" {
			cases = filepath.Join(filepath.Dir(*outPath), "netinfocases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "netinfocases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写步骤清单失败", err)
	}

	var out *os.File = os.Stdout
	if *outPath != "" {
		file, err := os.Create(*outPath)
		if err != nil {
			fail("创建报告文件失败", err)
		}
		defer file.Close()
		out = file
	}

	// ---- 选中下标 ----
	for _, line := range lines {
		fields := strings.Split(line, caseSep)
		if fields[0] != "prefer" {
			continue
		}
		fmt.Fprintf(out, "# %s\n", line)
		entries := parseEntries(unb64(fields[1]))
		preferred := ""
		if fields[2] != "-" {
			preferred = unb64(fields[2])
		}
		fmt.Fprintf(out, "prefer %d\n", netinfo.PreferredIPIndex(entries, preferred))
	}
}

func fail(message string, err error) {
	fmt.Fprintf(os.Stderr, "%s: %v\n", message, err)
	os.Exit(2)
}

// buildSteps 只产出 `prefer` 用例：entries 是逗号分隔的 IP 列表（空串表示没有地址），
// preferred 是上次选中的 IP（`-` 表示空串）。
func buildSteps() []string {
	prefer := func(entries []string, preferred string) string {
		return "prefer" + caseSep + b64(strings.Join(entries, ",")) + caseSep + dash(b64(preferred))
	}
	return []string{
		prefer(nil, ""),
		prefer(nil, "10.0.0.1"),
		prefer([]string{"10.0.0.1"}, ""),
		prefer([]string{"10.0.0.1"}, "10.0.0.1"),
		prefer([]string{"10.0.0.1"}, "10.0.0.9"),
		prefer([]string{"10.0.0.1", "10.0.0.2"}, "10.0.0.2"),
		prefer([]string{"10.0.0.1", "10.0.0.2"}, "10.0.0.9"),
		prefer([]string{"10.0.0.1", "10.0.0.1"}, "10.0.0.1"),
		prefer([]string{"10.0.0.2", "10.0.0.10", "10.0.0.9"}, "10.0.0.10"),
		prefer([]string{"192.168.1.5"}, "192.168.01.5"),
		prefer([]string{"192.168.1.5"}, " 192.168.1.5"),
		prefer([]string{"0.0.0.0", "255.255.255.255"}, "0.0.0.0"),
	}
}

func parseEntries(text string) []netinfo.LANIP {
	if text == "" {
		return nil
	}
	parts := strings.Split(text, ",")
	entries := make([]netinfo.LANIP, 0, len(parts))
	for index, ip := range parts {
		entries = append(entries, netinfo.LANIP{IP: ip, Adapter: "eth" + strconv.Itoa(index)})
	}
	return entries
}

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("base64 解码失败", err)
	}
	return string(raw)
}
