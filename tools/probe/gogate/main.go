// 门禁（`internal/gate/gate.go`）与设备规则（`internal/device/device.go`）的 Go oracle。
//
// 这里用一串**步骤**驱动真实实现：规则步骤直接调 `device` 包，HTTP 步骤走
// `gate.Wrap` 外层的真实处理器（`httptest.Recorder`，`RemoteAddr` 由步骤给定），
// 把状态码、关键头部、实体与设备名单快照逐行打印。
// `tools/probe/kotlin-gatecheck` 读同一份步骤清单跑 Kotlin 的 `GateApi` + `DeviceRules`，
// `scripts/check-gate.ps1` 逐行比对。
//
// 步骤清单既是输入也是唯一的事实来源：Go 侧先执行再写盘给 Kotlin 读，两边不可能因为
// 「各自硬编码一套用例」而分叉。
//
// 两处刻意归一化：`allowed_devices.color` 由 `crypto/rand` 随机分配，只比「是否落在 0..7」；
// `authorized_at` 两边各自取时钟，打印时统一成 TS。其余字段逐字比对。
//
// 用法：go run ./tools/probe/gogate -dbhome <数据库目录> -out <报告> [-cases <清单>]
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"

	"Canyou/internal/device"
	"Canyou/internal/gate"
	"Canyou/internal/storage"
)

// 合法设备指纹（8–64 位小写十六进制）。登记顺序决定主键 id，两边必须完全一致。
const (
	didA = "0123456789abcdef0123"
	didB = "fedcba9876543210fedc"
	didC = "00112233445566778899"
	didD = "aaaabbbbccccddddeeee"
	didE = "bbbbccccddddeeeeffff"
	didF = "ccccddddeeeeffff0000"
	didZ = "9999999999999999999999"
)

type probe struct {
	gate   *gate.Gate
	report io.Writer
	next   int
}

func main() {
	dbHome := flag.String("dbhome", filepath.Join("tools", "probe", "out", "a0", "gatedb"), "数据库目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径（空则与报告同目录）")
	flag.Parse()

	absDB, err := filepath.Abs(*dbHome)
	if err != nil {
		fail("解析数据库路径失败", err)
	}
	// config.DatabasePath() 读 LOCALAPPDATA：必须在任何存储访问之前改掉
	if err := os.RemoveAll(absDB); err != nil {
		fail("清理数据库目录失败", err)
	}
	if err := os.Setenv("LOCALAPPDATA", absDB); err != nil {
		fail("设置 LOCALAPPDATA 失败", err)
	}
	defer storage.CloseAll()

	var report io.Writer = os.Stdout
	if *outPath != "" {
		file, err := os.Create(*outPath)
		if err != nil {
			fail("创建报告文件失败", err)
		}
		defer file.Close()
		report = file
	}

	lines := buildSteps()
	cases := *casesPath
	if cases == "" {
		if *outPath != "" {
			cases = filepath.Join(filepath.Dir(*outPath), "gatecases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "gatecases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写用例清单失败", err)
	}

	p := &probe{gate: gate.New("probe"), report: report}
	for index, line := range lines {
		p.run(index, line)
	}
}

func fail(message string, err error) {
	fmt.Fprintf(os.Stderr, "%s: %v\n", message, err)
	os.Exit(2)
}

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("base64 解码失败", err)
	}
	return string(raw)
}

// ---- 步骤清单 ----

// buildSteps 生成步骤清单。字段一律用 tab 分隔，自由文本先 base64，避免中文或空白被拆错。
//
// 规则用例刻意覆盖 Go 的边角口径：`unicode.IsControl`（Cc）、`unicode.IsDigit`（Nd，含全角/
// 阿拉伯-印度数字）、按字节计的 1–3 位尾段、按 rune 计的 32 字上限、Unicode White_Space。
// 不喂非法 UTF-8：Kotlin 的 `String` 无法承载，真实入口（JSON 解码）也已把它换成 U+FFFD。
func buildSteps() []string {
	name32 := strings.Repeat("测", 32)
	name33 := strings.Repeat("测", 33)
	longWithControls := strings.Repeat("a\u0001", 20)
	steps := []string{
		// ---- A2-12：设备规则 ----
		"rule\tvalidname\t" + b64("小明的手机"),
		"rule\tvalidname\t" + b64(""),
		"rule\tvalidname\t" + b64(" "),
		"rule\tvalidname\t" + b64("\u0000"),
		"rule\tvalidname\t" + b64("\u007f"),
		"rule\tvalidname\t" + b64("\u00a0"),
		"rule\tvalidname\t" + b64(name32),
		"rule\tvalidname\t" + b64(name33),
		"rule\tvalidname\t" + b64("📱"),
		"rule\tvalidid\t" + b64("01234567"),
		"rule\tvalidid\t" + b64("0123456"),
		"rule\tvalidid\t" + b64(strings.Repeat("a", 64)),
		"rule\tvalidid\t" + b64(strings.Repeat("a", 65)),
		"rule\tvalidid\t" + b64("ABCDEF12"),
		"rule\tvalidid\t" + b64("0123456g"),
		"rule\tvalidid\t" + b64(""),
		"rule\tvalidtheme\t" + b64("dark"),
		"rule\tvalidtheme\t" + b64("light"),
		"rule\tvalidtheme\t" + b64("system"),
		"rule\tvalidtheme\t" + b64("auto"),
		"rule\tvalidtheme\t" + b64("Dark"),
		"rule\tvalidtheme\t" + b64(""),
		"rule\tsanitize\t" + b64("\u0001a\u0002b"),
		"rule\tsanitize\t" + b64(name33),
		"rule\tsanitize\t" + b64("  hello  "),
		"rule\tsanitize\t" + b64("\u00a0hi\u3000"),
		"rule\tsanitize\t" + b64("\t\n x \r"),
		"rule\tsanitize\t" + b64(longWithControls),
		"rule\tsanitize\t" + b64(""),
		"rule\twithiptail\t" + b64("电脑") + "\t192.168.1.76:1234",
		"rule\twithiptail\t" + b64("电脑-76-76") + "\t192.168.1.77:1",
		"rule\twithiptail\t" + b64("电脑-1234") + "\t192.168.1.7:1",
		"rule\twithiptail\t" + b64("电脑") + "\t[::1]:80",
		"rule\twithiptail\t" + b64("电脑") + "\tnohost",
		"rule\twithiptail\t" + b64("电脑") + "\t10.0.0.256:1",
		"rule\twithiptail\t" + b64("   ") + "\t127.0.0.1:1",
		"rule\twithiptail\t" + b64(name33) + "\t192.168.0.5:1",
		"rule\twithiptail\t" + b64("电脑-١-٢") + "\t1.2.3.9:1",
		"rule\twithiptail\t" + b64("电脑") + "\t[::1]",
		"rule\tpeerip\t1.2.3.4:5678",
		"rule\tpeerip\t[::1]:80",
		"rule\tpeerip\tnohost",
		"rule\tpeerip\t:80",
		"rule\tpeerip\ta:b:c",
		"rule\trandomcolor",

		// ---- A2-11：门禁 ----
		// 设密码后：接口自身可达、未授权导航出密码页、其余 403、favicon 直通
		"pwd\t" + b64("1234"),
		"dump\t" + didA + "," + didB,
		"req\tGET\t/\ttext/html\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/chat/status\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/favicon.ico\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/file.txt?did=" + didA + "\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/file.txt\t-\t-\t" + didA + "\t127.0.0.1:5678\t",

		// check：未登记不写库、只看 enabled；非法 did/非 POST/坏 JSON
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didA+`"}`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"xyz"}`),
		"req\tGET\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`null`),

		// unlock：密码错拒绝且不登记；正确密码登记并拼 IPv4 尾段
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didA+`","password":"错","name":"小明的手机"}`),
		"dump\t" + didA,
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didA+`","password":"1234","name":"小明的手机"}`),
		"dump\t" + didA + "," + didB,

		// 已授权：导航直达、header/query/多值 did 都放行；未授权导航出密码页
		"req\tGET\t/?did=" + didA + "\ttext/html\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/x\t-\t-\t" + didA + "\t127.0.0.1:5678\t",
		"req\tGET\t/x?did=ffffffffffffffffffffffff&did=" + didA + "\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/x?did=ffffffffffffffffffffffff\ttext/html\t-\t-\t127.0.0.1:5678\t",
		"req\tGET\t/x?did=" + didA + "\t-\t-\tXYZ123\t127.0.0.1:5678\t",

		// check 已登记：回传 id/did/name/theme；didB 仍未登记
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didA+`"}`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didB+`"}`),

		// 名字里的历史 IP 尾缀先剥离再拼当前尾段；IPv6 不加尾段
		"req\tPOST\t/gate/unlock\t-\t-\t-\t10.0.0.7:5000\t" +
			b64(`{"did":"`+didB+`","password":"1234","name":"电视-76-76"}`),
		"req\tPOST\t/gate/unlock\t-\t-\t-\t[::1]:5000\t" +
			b64(`{"did":"`+didC+`","password":"1234","name":"平板"}`),
		// 重复解锁保留首次名称
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didA+`","password":"1234","name":"一","name":"二"}`),
		"dump\t" + didA + "," + didB + "," + didC,

		// theme：已授权成功、非法选项 400、未授权 403、未登记 403
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didA+`","theme":"dark"}`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didA+`"}`),
		"dump\t" + didA,
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didA+`","theme":"auto"}`),
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didZ+`","theme":"light"}`),
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"XYZ","theme":"light"}`),

		// 未知 /gate 路径 404（带 no-store）；WebSocket 握手不算导航
		"req\tPOST\t/gate/nope\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{}`),
		"req\tGET\t/\ttext/html\twebsocket\t-\t127.0.0.1:5678\t",

		// 清空密码：全部直通；check 的 requiresPassword 变 false
		"pwd\t" + b64(""),
		"req\tGET\t/file.txt\t-\t-\t-\t127.0.0.1:5678\t",
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didZ+`","theme":"light"}`),
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didZ+`","name":"旧手机"}`),
		"req\tPOST\t/gate/theme\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didZ+`","theme":"light"}`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didD+`","extra":[1,2,{"a":true}],"name":null}`),
		"req\tPOST\t/gate/check\t-\t-\t-\t127.0.0.1:5678\t" + b64(`{"did":"`+didD+`","did":null}`),

		// 上报名的清洗与代理对：控制字符、长名、成对/孤立代理
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didD+`","name":"a\u0001b   "}`),
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didE+`","name":"\ud83d\udcf1"}`),
		"req\tPOST\t/gate/unlock\t-\t-\t-\t127.0.0.1:5678\t" +
			b64(`{"did":"`+didF+`","name":"\ud800"}`),
		"dump\t" + didA + "," + didB + "," + didC + "," + didD + "," + didE + "," + didF + "," + didZ,
	}
	return steps
}

// ---- 执行 ----

func (p *probe) run(index int, line string) {
	fields := strings.Split(line, "\t")
	op := fields[0]
	arg := ""
	if len(fields) > 1 {
		arg = fields[1]
	}
	if op == "req" && len(fields) > 2 {
		arg += " " + fields[2]
	}
	fmt.Fprintf(p.report, "=== %02d %s %s\n", index, op, arg)
	switch op {
	case "pwd":
		p.gate.SetPasswordHash(hashPassword(unb64(arg)))
	case "rule":
		p.rule(fields)
	case "req":
		p.request(fields)
	case "dump":
		p.dump(fields[1])
	default:
		fail("未知步骤: "+op, nil)
	}
}

func hashPassword(password string) string {
	if password == "" {
		return ""
	}
	sum := sha256.Sum256([]byte(password))
	return hex.EncodeToString(sum[:])
}

func (p *probe) rule(fields []string) {
	kind := fields[1]
	switch kind {
	case "peerip":
		// 地址是原样文本，不经过 base64（可能含 ':'）。
		fmt.Fprintf(p.report, "value %s\n", b64(device.PeerIP(&http.Request{RemoteAddr: field(fields, 2)})))
		return
	case "randomcolor":
		fmt.Fprintf(p.report, "value %s\n", colorBand(device.RandomAvatarColor()))
		return
	}
	arg := unb64(field(fields, 2))
	switch kind {
	case "validname":
		fmt.Fprintf(p.report, "value %t\n", device.ValidName(arg))
	case "validid":
		fmt.Fprintf(p.report, "value %t\n", device.ValidID(arg))
	case "validtheme":
		fmt.Fprintf(p.report, "value %t\n", device.ValidTheme(arg))
	case "sanitize":
		fmt.Fprintf(p.report, "value %s\n", b64(device.SanitizeName(arg)))
	case "withiptail":
		fmt.Fprintf(p.report, "value %s\n", b64(device.WithIPTail(arg, field(fields, 3))))
	default:
		fail("未知规则: "+kind, nil)
	}
}

func (p *probe) request(fields []string) {
	method := fields[1]
	target := fields[2]
	accept := field(fields, 3)
	upgrade := field(fields, 4)
	didHeader := field(fields, 5)
	remote := field(fields, 6)
	body := unb64(field(fields, 7))

	request := httptest.NewRequest(method, target, bytes.NewReader([]byte(body)))
	request.RemoteAddr = remote
	if accept != "-" {
		request.Header.Set("Accept", accept)
	}
	if upgrade != "-" {
		request.Header.Set("Upgrade", upgrade)
	}
	if didHeader != "-" {
		request.Header.Set("X-Device-ID", didHeader)
	}
	before := p.next
	recorder := httptest.NewRecorder()
	p.gate.Wrap(http.HandlerFunc(func(writer http.ResponseWriter, _ *http.Request) {
		p.next++
		writer.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = io.WriteString(writer, "next")
	})).ServeHTTP(recorder, request)

	contentType := recorder.Header().Get("Content-Type")
	fmt.Fprintf(p.report, "status %d\n", recorder.Code)
	fmt.Fprintf(p.report, "ct %s\n", dash(contentType))
	fmt.Fprintf(p.report, "cc %s\n", dash(recorder.Header().Get("Cache-Control")))
	if strings.HasPrefix(contentType, "text/html") {
		// 密码页由真实模板渲染，两端内容不可能一致：只比「确实走了密码页」这一条
		fmt.Fprintln(p.report, "body PAGE")
	} else {
		fmt.Fprintf(p.report, "body %s\n", b64(recorder.Body.String()))
	}
	if p.next > before {
		fmt.Fprintln(p.report, "next 1")
	} else {
		fmt.Fprintln(p.report, "next 0")
	}
}

func (p *probe) dump(spec string) {
	ids, err := storage.LoadAllowedDeviceIDs()
	if err != nil {
		fail("读取设备名单失败", err)
	}
	sort.Strings(ids)
	fmt.Fprintf(p.report, "allowed %s\n", dash(strings.Join(ids, ",")))
	for _, did := range strings.Split(spec, ",") {
		details, err := storage.GetDeviceDetails(did)
		if err != nil {
			fmt.Fprintf(p.report, "row %s -\n", did)
			continue
		}
		fmt.Fprintf(p.report, "row %s id=%d name=%s theme=%s color=%s auth=%s\n",
			did, details.ID, dash(b64(details.Name)), dash(details.Theme),
			colorBand(details.Color), stamp(details.AuthorizedAt))
	}
}

// colorBand 把随机底色归一到「范围」：crypto/rand 的取值两边不可能相同，只比区间
func colorBand(color int) string {
	if color >= 0 && color < device.AvatarColors {
		return "auto"
	}
	return fmt.Sprintf("out:%d", color)
}

var stampPattern = regexp.MustCompile(`\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})`)

func stamp(text string) string {
	if text == "" {
		return "-"
	}
	return dash(stampPattern.ReplaceAllString(text, "TS"))
}

func field(fields []string, index int) string {
	if index >= len(fields) {
		return ""
	}
	return fields[index]
}

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}
