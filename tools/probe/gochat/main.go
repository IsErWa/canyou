// 聊天（`internal/chat/chat.go`）的 Go oracle。
//
// 这里不直接调房间内部函数，而是起一个**真监听**的 HTTP 服务、把 `/ws/chat` 交给真实的
// `chat.Manager`，再用一个最小原始 WebSocket 客户端按步骤清单操作：握手、发帧、收帧、关帧。
// `tools/probe/kotlin-chatcheck` 读同一份清单跑 Kotlin 的 `ChatManager` + `HttpServer` + `WsConn`，
// `scripts/check-chat.ps1` 逐行比对。
//
// 清单由 Go 侧先执行再写盘，两边跑的是同一份步骤，不存在「各写一套用例」的分叉。
// 两处归一化：事件里的 `time` 统一成 TS；未带 `?id=` 时的随机连接标识（24 位十六进制）统一成 CID。
// 端口由内核分配，所以头部里的 Host/Origin 用 `{host}` 占位，两边执行时各自替换。
//
// 用法：go run ./tools/probe/gochat -dbhome <目录> -out <报告> [-cases <清单>]
package main

import (
	"bufio"
	"encoding/base64"
	"encoding/binary"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"Canyou/internal/chat"
	"Canyou/internal/storage"
)

// 合法设备指纹（8–64 位小写十六进制），长度刻意不是 24，免得被随机标识归一化误伤。
const (
	didA = "0123456789abcdef0123"
	didB = "fedcba9876543210fedc"
	didC = "00112233445566778899"
	didD = "aaaabbbbccccddddeeee"
)

// 客户端握手用的固定 key：Sec-WebSocket-Accept 只取决于它，两边才能逐字比对
const wsKey = "dGhlIHNhbXBsZSBub25jZQ=="

const (
	opText   = 0x1
	opBinary = 0x2
	opClose  = 0x8
	opPing   = 0x9
	opPong   = 0xA
)

type probe struct {
	manager *chat.Manager
	host    string
	report  io.Writer
	conns   map[string]*peer
}

type peer struct {
	conn net.Conn
	br   *bufio.Reader
}

type frame struct {
	fin     bool
	opcode  int
	payload []byte
}

func main() {
	dbHome := flag.String("dbhome", filepath.Join("tools", "probe", "out", "a0", "chatdb"), "数据库目录")
	outPath := flag.String("out", "", "报告输出文件（空则写 stdout）")
	casesPath := flag.String("cases", "", "步骤清单输出路径（空则与报告同目录）")
	flag.Parse()

	absDB, err := filepath.Abs(*dbHome)
	if err != nil {
		fail("解析数据库路径失败", err)
	}
	if err := os.RemoveAll(absDB); err != nil {
		fail("清理数据库目录失败", err)
	}
	if err := os.MkdirAll(absDB, 0o755); err != nil {
		fail("创建数据库目录失败", err)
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
			cases = filepath.Join(filepath.Dir(*outPath), "chatcases.txt")
		} else {
			cases = filepath.Join("tools", "probe", "out", "a0", "chatcases.txt")
		}
	}
	if err := os.MkdirAll(filepath.Dir(cases), 0o755); err != nil {
		fail("创建清单目录失败", err)
	}
	if err := os.WriteFile(cases, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		fail("写用例清单失败", err)
	}

	p := &probe{manager: chat.NewManager(filepath.Join(absDB, "canyou.db")), report: report, conns: map[string]*peer{}}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p.manager.ServeWebSocket(w, r)
	}))
	defer server.Close()
	p.host = strings.TrimPrefix(server.URL, "http://")

	for _, line := range lines {
		p.run(line)
	}
	for name, c := range p.conns {
		c.conn.Close()
		delete(p.conns, name)
	}
}

func fail(message string, err error) {
	fmt.Fprintf(os.Stderr, "%s: %v\n", message, err)
	os.Exit(2)
}

func (p *probe) printf(format string, args ...any) {
	fmt.Fprintf(p.report, format, args...)
}

// ---- 步骤清单 ----

func b64(text string) string { return base64.StdEncoding.EncodeToString([]byte(text)) }

func unb64(text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	if err != nil {
		fail("base64 解码失败", err)
	}
	return string(raw)
}

// wsHeaders 是合法升级请求的头部；`{host}` 由执行方替换成实际监听地址。
func wsHeaders(origin string) string {
	return strings.Join([]string{
		"Host: {host}",
		"Upgrade: websocket",
		"Connection: Upgrade",
		"Sec-WebSocket-Key: " + wsKey,
		"Sec-WebSocket-Version: 13",
		"Origin: " + origin,
	}, "\n")
}

func buildSteps() []string {
	nameA := "手机A"
	nameB := "手机B"
	unmasked := append([]byte{0x81, byte(len(`{"type":"message","text":"x"}`))}, []byte(`{"type":"message","text":"x"}`)...)
	big := make([]byte, 16385)
	for i := range big {
		big[i] = 'a'
	}
	oversized := maskFrame(opText, big)
	manyIDs := make([]string, 201)
	for i := range manyIDs {
		manyIDs[i] = strconv.Itoa(i + 1)
	}
	longRequestID := strings.Repeat("r", 65)

	target := func(query string) string { return b64("/ws/chat" + query) }
	headers := func(spec string) string { return b64(spec) }

	steps := []string{
		// ---- 未开启：先设 Cache-Control 再 403 ----
		"dial\tR0\tGET\t" + target("?id="+didA) + "\t" + headers(wsHeaders("http://{host}")),
		"enable",

		// ---- 握手拒绝分支（顺序照 gorilla：connection → upgrade → method → version → origin → key）----
		"dial\tR1\tPOST\t" + target("") + "\t" + headers(wsHeaders("http://{host}")),
		"dial\tR2\tGET\t" + target("") + "\t" + headers("Host: {host}"),
		"dial\tR3\tGET\t" + target("") + "\t" + headers(strings.Join([]string{
			"Host: {host}",
			"Upgrade: websocket",
			"Connection: Upgrade",
			"Sec-WebSocket-Key: " + wsKey,
			"Sec-WebSocket-Version: 8",
			"Origin: http://{host}",
		}, "\n")),
		"dial\tR4\tGET\t" + target("") + "\t" + headers(wsHeaders("http://evil.example")),
		"dial\tR5\tGET\t" + target("") + "\t" + headers(strings.Join([]string{
			"Host: {host}",
			"Upgrade: websocket",
			"Connection: Upgrade",
			"Sec-WebSocket-Version: 13",
			"Origin: http://{host}",
		}, "\n")),
		"dial\tR6\tGET\t" + target("") + "\t" + headers(strings.Join([]string{
			"Host: {host}",
			"Connection: keep-alive",
		}, "\n")),
		"dial\tR7\tPUT\t" + target("") + "\t" + headers(wsHeaders("http://{host}")),
		// 版本不对又缺 key：先撞版本
		"dial\tR8\tGET\t" + target("") + "\t" + headers(strings.Join([]string{
			"Host: {host}",
			"Upgrade: websocket",
			"Connection: Upgrade",
			"Sec-WebSocket-Version: 13",
		}, "\n")),

		// ---- 正常加入：welcome → ready → presence ----
		"dial\tA\tGET\t" + target("?id="+didA+"&name="+url.QueryEscape(nameA)) + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tA",
		"dial\tB\tGET\t" + target("?id="+didB+"&name="+url.QueryEscape(nameB)) + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tA",
		"drain\tB",

		// ---- 消息：正常 / 坏 JSON / 大小写键 / 全空白 ----
		"send\tA\t" + b64(`{"type":"message","text":"你好 <b>&","requestId":"r1"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"TYPE":"MESSAGE","Text":"  hi  ","RequestID":"r2"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"message","text":"   ","requestId":"r3"}`),
		"drain\tA",

		// ---- 改名与底色：广播 + 写回门禁名单 ----
		"send\tA\t" + b64(`{"type":"rename","name":" 新名字 "}`),
		"drain\tA",
		"drain\tB",
		"send\tB\t" + b64(`{"type":"rename","name":"B2","requestId":"rn"}`),
		"drain\tA",
		"drain\tB",
		"send\tB\t" + b64(`{"type":"color","color":3,"requestId":"rc"}`),
		"drain\tA",
		"drain\tB",
		"send\tB\t" + b64(`{"type":"color","color":8}`),
		"drain\tB",

		// ---- 隐藏 / 删除 / 已读 / 可见 / 保留 ----
		"send\tA\t" + b64(`{"type":"hide","ids":[1],"requestId":"h1"}`),
		"drain\tA",
		"drain\tB",
		"send\tB\t" + b64(`{"type":"delete","ids":[2],"requestId":"d0"}`),
		"drain\tB",
		"drain\tA",
		"send\tA\t" + b64(`{"type":"delete","ids":[1],"requestId":"d1"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"read","lastId":2}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"visible","limit":5,"requestId":"v1"}`),
		"drain\tA",
		"drain\tB",
		"send\tB\t" + b64(`{"type":"visible","limit":0}`),
		"drain\tB",
		"send\tA\t" + b64(`{"type":"retention","limit":2,"requestId":"t1"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"message","text":"三","requestId":"r4"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"retention","limit":1,"requestId":"t2"}`),
		"drain\tA",
		"drain\tB",
		"send\tA\t" + b64(`{"type":"retention","limit":0}`),
		"drain\tA",

		// ---- 参数边界 ----
		"send\tA\t" + b64(`{"type":"message","text":"x","requestId":"`+longRequestID+`"}`),
		"drain\tA",
		"send\tA\t" + b64(`{"type":"hide","ids":[]}`),
		"drain\tA",
		"send\tA\t" + b64(`{"type":"delete","ids":[]}`),
		"drain\tA",
		"send\tA\t" + b64(`{"type":"hide","ids":[`+strings.Join(manyIDs, ",")+`]}`),
		"drain\tA",
		"send\tA\t" + b64(`{"type":"nope"}`),
		"drain\tA",
		"send\tA\t" + b64(`[]`),
		"drain\tA",

		// ---- 随机标识的连接：welcome 的 clientId 归一化成 CID ----
		"dial\tC\tGET\t" + target("") + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tA",
		"drain\tB",
		"drain\tC",
		"send\tC\t" + b64(`{"type":"message","text":"C","requestId":"c1"}`),
		"drain\tC",
		"drain\tA",
		"drain\tB",

		// ---- 关闭：回声 + 离开广播 ----
		"close\tC\t1000",
		"drain\tC",
		"drain\tA",
		"drain\tB",
		"close\tB\t1000",
		"drain\tB",
		"drain\tA",
		"close\tA\t1000",
		"drain\tA",

		// ---- 重连：权威名覆盖 URL 的 name，设备序号与已读水位线回填 ----
		"dial\tA2\tGET\t" + target("?id="+didA+"&name="+url.QueryEscape("别的")) + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tA2",
		"send\tA2\t" + b64(`{"type":"message","text":"again","requestId":"a1"}`),
		"drain\tA2",
		"close\tA2\t1000",
		"drain\tA2",

		// ---- 帧层：未掩码 → 1002；超 16 KiB → 1009 ----
		"dial\tP1\tGET\t" + target("?id="+didD) + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tP1",
		"raw\tP1\t" + b64(string(unmasked)),
		"drain\tP1",
		"dial\tP2\tGET\t" + target("?id="+didC) + "\t" + headers(wsHeaders("http://{host}")),
		"drain\tP2",
		"raw\tP2\t" + b64(string(oversized)),
		"drain\tP2",

		"disable",
		// 关闭后握手不再放行
		"dial\tR9\tGET\t" + target("?id="+didA) + "\t" + headers(wsHeaders("http://{host}")),
	}
	return steps
}

// ---- 执行 ----

func (p *probe) run(line string) {
	p.printf("# %s\n", line)
	fields := strings.Split(line, "\t")
	switch fields[0] {
	case "enable":
		if err := p.manager.Enable(); err != nil {
			p.printf("fatal enable %v\n", err)
		}
	case "disable":
		p.manager.Disable()
	case "dial":
		p.dial(fields)
	case "send":
		p.send(fields[1], []byte(unb64(fields[2])))
	case "raw":
		p.rawBytes(fields[1], []byte(unb64(fields[2])))
	case "close":
		code, _ := strconv.Atoi(fields[2])
		p.closeConn(fields[1], code)
	case "drain":
		p.drain(fields[1])
	default:
		p.printf("fatal 未知步骤 %s\n", fields[0])
	}
}

func (p *probe) dial(fields []string) {
	name := fields[1]
	method := fields[2]
	target := unb64(fields[3])
	headers := unb64(fields[4])

	conn, err := net.DialTimeout("tcp", p.host, 5*time.Second)
	if err != nil {
		p.printf("%s dial-error %v\n", name, err)
		return
	}
	c := &peer{conn: conn, br: bufio.NewReader(conn)}
	p.conns[name] = c

	var request strings.Builder
	request.WriteString(method + " " + target + " HTTP/1.1\r\n")
	for _, line := range strings.Split(headers, "\n") {
		if line == "" {
			continue
		}
		at := strings.Index(line, ": ")
		if at < 0 {
			continue
		}
		request.WriteString(line[:at] + ": " + strings.ReplaceAll(line[at+2:], "{host}", p.host) + "\r\n")
	}
	request.WriteString("\r\n")
	conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	if _, err := conn.Write([]byte(request.String())); err != nil {
		p.printf("%s write-error %v\n", name, err)
		return
	}

	conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	status, head, body := c.readResponse()
	p.printf("%s status %d\n", name, status)
	p.printf("%s hdr accept %s\n", name, dash(b64(head["sec-websocket-accept"])))
	p.printf("%s hdr upgrade %s\n", name, dash(b64(head["upgrade"])))
	p.printf("%s hdr connection %s\n", name, dash(b64(head["connection"])))
	p.printf("%s hdr version %s\n", name, dash(b64(head["sec-websocket-version"])))
	p.printf("%s hdr cache-control %s\n", name, dash(b64(head["cache-control"])))
	p.printf("%s hdr content-type %s\n", name, dash(b64(head["content-type"])))
	p.printf("%s hdr nosniff %s\n", name, dash(b64(head["x-content-type-options"])))
	p.printf("%s hdr content-length %s\n", name, dash(b64(head["content-length"])))
	p.printf("%s body %s\n", name, dash(b64(string(body))))

	if status != 101 {
		conn.Close()
		delete(p.conns, name)
	}
}

func (c *peer) readResponse() (int, map[string]string, []byte) {
	head := map[string]string{}
	line, err := c.br.ReadString('\n')
	if err != nil {
		return 0, head, nil
	}
	parts := strings.SplitN(strings.TrimRight(line, "\r\n"), " ", 3)
	status := 0
	if len(parts) >= 2 {
		status, _ = strconv.Atoi(parts[1])
	}
	for {
		line, err := c.br.ReadString('\n')
		if err != nil {
			break
		}
		line = strings.TrimRight(line, "\r\n")
		if line == "" {
			break
		}
		at := strings.Index(line, ":")
		if at <= 0 {
			continue
		}
		head[strings.ToLower(strings.TrimSpace(line[:at]))] = strings.TrimSpace(line[at+1:])
	}
	var body []byte
	if cl, ok := head["content-length"]; ok {
		if n, err := strconv.Atoi(cl); err == nil && n > 0 {
			body = make([]byte, n)
			if _, err := io.ReadFull(c.br, body); err != nil {
				body = nil
			}
		}
	}
	return status, head, body
}

func (p *probe) send(name string, payload []byte) {
	c := p.conns[name]
	if c == nil {
		return
	}
	c.write(maskFrame(opText, payload))
}

func (p *probe) rawBytes(name string, payload []byte) {
	c := p.conns[name]
	if c == nil {
		return
	}
	c.write(payload)
}

func (p *probe) closeConn(name string, code int) {
	c := p.conns[name]
	if c == nil {
		return
	}
	data := []byte{byte(code >> 8), byte(code)}
	c.write(maskFrame(opClose, data))
}

func (c *peer) write(payload []byte) {
	c.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	_, _ = c.conn.Write(payload)
}

// drain 读到 250ms 内没有新帧为止（第一帧等 250ms，后续等 100ms）。
// 房间线程串行落库与广播，同一连接上的顺序是确定的，所以「静下来」等价于「这一轮投递完了」。
func (p *probe) drain(name string) {
	c := p.conns[name]
	if c == nil {
		p.printf("%s none\n", name)
		return
	}
	first := true
	for {
		wait := 100 * time.Millisecond
		if first {
			wait = 250 * time.Millisecond
		}
		c.conn.SetReadDeadline(time.Now().Add(wait))
		f, err := c.readFrame()
		if err != nil {
			if first {
				p.printf("%s none\n", name)
			}
			return
		}
		first = false
		p.printFrame(name, f)
	}
}

func (p *probe) printFrame(name string, f frame) {
	switch f.opcode {
	case opText:
		p.printf("%s text %s\n", name, b64(normalize(string(f.payload))))
	case opBinary:
		p.printf("%s bin %d\n", name, len(f.payload))
	case opClose:
		code, reason := closeInfo(f.payload)
		p.printf("%s close %d %s\n", name, code, dash(b64(reason)))
	case opPing:
		p.printf("%s ping %s\n", name, dash(b64(string(f.payload))))
	case opPong:
		p.printf("%s pong %s\n", name, dash(b64(string(f.payload))))
	default:
		p.printf("%s opcode %d %d\n", name, f.opcode, len(f.payload))
	}
}

func (c *peer) readFrame() (frame, error) {
	var f frame
	b0, err := c.br.ReadByte()
	if err != nil {
		return f, err
	}
	b1, err := c.br.ReadByte()
	if err != nil {
		return f, err
	}
	f.fin = b0&0x80 != 0
	f.opcode = int(b0 & 0x0F)
	masked := b1&0x80 != 0
	length := int64(b1 & 0x7F)
	switch length {
	case 126:
		var ext [2]byte
		if _, err := io.ReadFull(c.br, ext[:]); err != nil {
			return f, err
		}
		length = int64(binary.BigEndian.Uint16(ext[:]))
	case 127:
		var ext [8]byte
		if _, err := io.ReadFull(c.br, ext[:]); err != nil {
			return f, err
		}
		length = int64(binary.BigEndian.Uint64(ext[:]))
	}
	var key [4]byte
	if masked {
		if _, err := io.ReadFull(c.br, key[:]); err != nil {
			return f, err
		}
	}
	f.payload = make([]byte, length)
	if _, err := io.ReadFull(c.br, f.payload); err != nil {
		return f, err
	}
	if masked {
		for i := range f.payload {
			f.payload[i] ^= key[i&3]
		}
	}
	return f, nil
}

// maskFrame 组一个客户端方向的帧（带掩码），固定掩码键保证两次运行完全一致。
func maskFrame(opcode int, payload []byte) []byte {
	key := [4]byte{0x11, 0x22, 0x33, 0x44}
	out := make([]byte, 0, len(payload)+14)
	out = append(out, byte(opcode)|0x80, 0x80)
	switch {
	case len(payload) < 126:
		out[1] |= byte(len(payload))
	case len(payload) <= 0xFFFF:
		out[1] |= 126
		out = append(out, byte(len(payload)>>8), byte(len(payload)))
	default:
		out[1] |= 127
		var ext [8]byte
		binary.BigEndian.PutUint64(ext[:], uint64(len(payload)))
		out = append(out, ext[:]...)
	}
	out = append(out, key[:]...)
	for i, b := range payload {
		out = append(out, b^key[i&3])
	}
	return out
}

func closeInfo(payload []byte) (int, string) {
	if len(payload) < 2 {
		return 1005, ""
	}
	return int(binary.BigEndian.Uint16(payload[:2])), string(payload[2:])
}

// normalize 抹掉两边必然不同的两处：事件时间戳与随机连接标识。
var (
	timePattern = regexp.MustCompile(`"time":"[^"]*"`)
	cidPattern  = regexp.MustCompile(`"clientId":"[0-9a-f]{24}"`)
)

func normalize(text string) string {
	return cidPattern.ReplaceAllString(timePattern.ReplaceAllString(text, `"time":"TS"`), `"clientId":"CID"`)
}

func dash(text string) string {
	if text == "" {
		return "-"
	}
	return text
}
