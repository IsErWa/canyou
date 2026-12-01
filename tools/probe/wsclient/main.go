// Command wsclient 是 Phase 0 探针 A0-3 的互通对端。
//
// 它用的是 PC 版实际依赖的 github.com/gorilla/websocket —— 也就是「事实标准」本身，
// 而不是另一个手写实现。自写的 WsLite.java 只有在和它双向互通且协议细节一致时才算过关。
//
// 两种角色：
//
//	wsclient -dial ws://127.0.0.1:PORT/ws/chat -script "<动作;动作>"
//	wsclient -serve 127.0.0.1:0 -script "<动作;动作>"   // 先打印 LISTEN <addr>
//
// 行为刻意复刻 internal/chat/chat.go 的握手前置检查（Cache-Control、仅 GET、同源判定）
// 与 gorilla 的默认处理器（收到 ping 回 pong、收到 close 回声同码空 reason、读上限 16 KB）。
//
// 脚本为空时，-serve 退化为「只负责拒绝非法握手」的信封服务，供 Java 侧比对 400/403/405 报文。
//
// 输出协议：每条动作成功打印 `OK <动作>`，失败打印 `FAIL <原因>` 并以非 0 退出。
package main

import (
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/gorilla/websocket"
)

// readLimit 与 chat.go 的 c.conn.SetReadLimit(16 * 1024) 一致：
// 超限必须由协议层主动以 1009 断开，探针靠它比对自写实现的判定是否同等严格。
const readLimit = 16 * 1024

// controlWait 对应 gorilla 的 writeWait（1 秒），只用于控制帧写超时。
const controlWait = time.Second

type event struct {
	kind string // text / binary / ping / pong / close / readerr
	code int
	text string
	data []byte
}

type peer struct {
	conn   *websocket.Conn
	events chan event
}

func newPeer(c *websocket.Conn) *peer {
	p := &peer{conn: c, events: make(chan event, 64)}
	c.SetReadLimit(readLimit)
	c.SetPingHandler(func(data string) error {
		// 先回 pong 再记账：脚本里 `expect-ping` 之后常常紧跟 `send-close`，回 pong 在读循环、
		// 发 close 在脚本线程，先记账会让关闭帧偶尔抢在 pong 前面发出，对端就只看到 close
		// 而看不到 pong（K-62 的偶发门禁失败）。顺序与 WsLite 的 OP_PING 分支保持一致。
		err := c.WriteControl(websocket.PongMessage, []byte(data), time.Now().Add(controlWait))
		p.push(event{kind: "ping", data: []byte(data)})
		return err
	})
	c.SetPongHandler(func(data string) error {
		p.push(event{kind: "pong", data: []byte(data)})
		return nil
	})
	// 保持 gorilla 默认回声语义：同状态码、reason 置空。
	// 回显失败不能当读错误上报：先发过 close 的一端再收到对端 close 时，这里必然拿到
	// ErrCloseSent，若把错误返回给读循环，CloseError 就被替换成普通错误，探针看不到关闭码。
	c.SetCloseHandler(func(code int, text string) error {
		_ = c.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, ""),
			time.Now().Add(controlWait))
		return nil
	})
	go p.pump()
	return p
}

func (p *peer) push(e event) {
	select {
	case p.events <- e:
	default:
	}
}

func (p *peer) pump() {
	for {
		mt, data, err := p.conn.ReadMessage()
		if err != nil {
			var ce *websocket.CloseError
			if errors.As(err, &ce) {
				p.push(event{kind: "close", code: ce.Code, text: ce.Text})
			} else {
				p.push(event{kind: "readerr", text: err.Error()})
			}
			return
		}
		switch mt {
		case websocket.TextMessage:
			p.push(event{kind: "text", data: data})
		case websocket.BinaryMessage:
			p.push(event{kind: "binary", data: data})
		}
	}
}

// payload 是 Java 侧共用的确定性载荷：第 i 字节 = 'a' + i%26。
func payload(n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte('a' + i%26)
	}
	return b
}

func num(s string) (int, error) {
	v, err := strconv.Atoi(strings.TrimSpace(s))
	if err != nil {
		return 0, fmt.Errorf("数字参数无效: %q", s)
	}
	return v, nil
}

func (p *peer) wait(kind string, timeout time.Duration) (event, error) {
	select {
	case e := <-p.events:
		if e.kind != kind {
			return e, fmt.Errorf("期望 %s，实际收到 %s", kind, describe(e))
		}
		return e, nil
	case <-time.After(timeout):
		return event{}, fmt.Errorf("等待 %s 超时", kind)
	}
}

func describe(e event) string {
	if e.kind == "close" {
		return fmt.Sprintf("close(%d %q)", e.code, e.text)
	}
	if len(e.data) > 0 {
		return fmt.Sprintf("%s(%d 字节)", e.kind, len(e.data))
	}
	return e.kind
}

// run 逐条执行脚本；任一条失败立刻返回，由 main 打印 FAIL。
func (p *peer) run(script string) error {
	for _, step := range strings.Split(script, ";") {
		step = strings.TrimSpace(step)
		if step == "" {
			continue
		}
		if err := p.step(step); err != nil {
			return fmt.Errorf("%s: %w", step, err)
		}
		fmt.Printf("OK %s\n", step)
	}
	return nil
}

func (p *peer) step(step string) error {
	parts := strings.Split(step, ":")
	verb := strings.TrimSpace(parts[0])
	arg := func(i int) string {
		if len(parts) > i {
			return strings.TrimSpace(parts[i])
		}
		return ""
	}
	switch verb {
	case "send-text":
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		return p.conn.WriteMessage(websocket.TextMessage, payload(n))
	case "send-bin":
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		return p.conn.WriteMessage(websocket.BinaryMessage, payload(n))
	case "send-frag":
		// NextWriter 会按写缓冲自然切帧，等价于「服务端/客户端自发分片」
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		w, err := p.conn.NextWriter(websocket.TextMessage)
		if err != nil {
			return err
		}
		if _, err = w.Write(payload(n)); err != nil {
			return err
		}
		return w.Close()
	case "send-ping":
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		return p.conn.WriteControl(websocket.PingMessage, payload(n), time.Now().Add(controlWait))
	case "send-pong":
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		return p.conn.WriteControl(websocket.PongMessage, payload(n), time.Now().Add(controlWait))
	case "send-close":
		code, err := num(arg(1))
		if err != nil {
			return err
		}
		reason := ""
		if len(parts) > 2 {
			reason = strings.Join(parts[2:], ":")
		}
		return p.conn.WriteMessage(websocket.CloseMessage, websocket.FormatCloseMessage(code, reason))
	case "rawsend":
		raw, err := hex.DecodeString(arg(1))
		if err != nil {
			return fmt.Errorf("十六进制参数无效: %w", err)
		}
		_, err = p.conn.UnderlyingConn().Write(raw)
		return err
	case "expect-text":
		return p.expectData("text", arg(1))
	case "expect-bin":
		return p.expectData("binary", arg(1))
	case "expect-frag":
		// 对端分片发出，ReadMessage 会自动拼接，内容比对与普通文本一致
		return p.expectData("text", arg(1))
	case "expect-ping":
		_, err := p.wait("ping", 10*time.Second)
		return err
	case "expect-pong":
		_, err := p.wait("pong", 10*time.Second)
		return err
	case "expect-close":
		code, err := num(arg(1))
		if err != nil {
			return err
		}
		e, err := p.wait("close", 10*time.Second)
		if err != nil {
			return err
		}
		if e.code != code {
			return fmt.Errorf("关闭码期望 %d，实际 %d（reason=%q）", code, e.code, e.text)
		}
		if len(parts) > 2 && e.text != strings.Join(parts[2:], ":") {
			return fmt.Errorf("关闭原因期望 %q，实际 %q", strings.Join(parts[2:], ":"), e.text)
		}
		return nil
	case "expect-readerr":
		_, err := p.wait("readerr", 10*time.Second)
		return err
	case "expect-silence":
		ms, err := num(arg(1))
		if err != nil {
			return err
		}
		select {
		case e := <-p.events:
			return fmt.Errorf("期望 %d ms 静默，却收到 %s", ms, describe(e))
		case <-time.After(time.Duration(ms) * time.Millisecond):
			return nil
		}
	case "sleep":
		ms, err := num(arg(1))
		if err != nil {
			return err
		}
		time.Sleep(time.Duration(ms) * time.Millisecond)
		return nil
	case "limit":
		n, err := num(arg(1))
		if err != nil {
			return err
		}
		p.conn.SetReadLimit(int64(n))
		return nil
	default:
		return fmt.Errorf("未知动作 %q", verb)
	}
}

func (p *peer) expectData(kind string, arg string) error {
	n, err := num(arg)
	if err != nil {
		return err
	}
	e, err := p.wait(kind, 10*time.Second)
	if err != nil {
		return err
	}
	want := payload(n)
	if len(e.data) != len(want) {
		return fmt.Errorf("长度期望 %d，实际 %d", len(want), len(e.data))
	}
	for i := range want {
		if e.data[i] != want[i] {
			return fmt.Errorf("第 %d 字节期望 %d，实际 %d", i, want[i], e.data[i])
		}
	}
	return nil
}

// chatSameOrigin 与 internal/chat/chat.go 同名函数等价：
// Origin 缺失也会被拒（Scheme 为空匹配不上 http），浏览器发起的 WS 一定带 Origin，所以这不是问题，
// 但探针必须知道「不带 Origin 的客户端在 PC 上拿到的是 403」。
func chatSameOrigin(r *http.Request) bool {
	origin, err := url.Parse(r.Header.Get("Origin"))
	if err != nil {
		return false
	}
	return origin.Scheme == "http" && origin.User == nil &&
		strings.EqualFold(origin.Host, r.Host) &&
		origin.Path == "" && origin.RawQuery == "" && origin.Fragment == ""
}

func upgrader() websocket.Upgrader {
	return websocket.Upgrader{
		CheckOrigin:      chatSameOrigin,
		HandshakeTimeout: 3 * time.Second,
		ReadBufferSize:   1024,
		WriteBufferSize:  1024,
	}
}

func main() {
	dialURL := flag.String("dial", "", "作为客户端连接的目标 ws:// URL")
	serveAddr := flag.String("serve", "", "作为服务端监听的地址，127.0.0.1:0 表示随机端口")
	script := flag.String("script", "", "动作脚本，分号分隔")
	flag.Parse()

	switch {
	case *serveAddr != "":
		serve(*serveAddr, *script)
	case *dialURL != "":
		dialOut(*dialURL, *script)
	default:
		fmt.Fprintln(os.Stderr, "用法: wsclient -dial <ws url> -script <脚本> | -serve <addr> -script <脚本>")
		os.Exit(2)
	}
}

func dialOut(target string, script string) {
	d := websocket.Dialer{HandshakeTimeout: 3 * time.Second}
	// gorilla 不会自己带 Origin，而 chat.go 的 chatSameOrigin 不带 Origin 就拒（403）。
	// 浏览器发起 ws:// 时一定会带 Origin: http://<host>，这里照它补上，否则对端根本连不上。
	header := http.Header{}
	if u, err := url.Parse(target); err == nil {
		header.Set("Origin", "http://"+u.Host)
	}
	c, resp, err := d.Dial(target, header)
	if err != nil {
		status := 0
		if resp != nil {
			status = resp.StatusCode
		}
		fmt.Printf("FAIL 握手失败 status=%d: %v\n", status, err)
		os.Exit(1)
	}
	defer c.Close()
	watchdog(script)
	if err := newPeer(c).run(script); err != nil {
		fmt.Printf("FAIL %v\n", err)
		os.Exit(1)
	}
	fmt.Println("DONE")
}

func serve(addr string, script string) {
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		fmt.Printf("FAIL 监听失败: %v\n", err)
		os.Exit(1)
	}
	fmt.Printf("LISTEN %s\n", ln.Addr().String())
	os.Stdout.Sync()

	finished := make(chan error, 1)
	mux := http.NewServeMux()
	mux.HandleFunc("/ws/chat", func(w http.ResponseWriter, r *http.Request) {
		// 以下三段照抄 chat.go ServeWebSocket 的顺序，握手失败报文要与 PC 可比
		w.Header().Set("Cache-Control", "no-store")
		if r.Method != http.MethodGet {
			http.Error(w, "消息连接仅支持 GET", http.StatusMethodNotAllowed)
			return
		}
		up := upgrader()
		conn, err := up.Upgrade(w, r, nil)
		if err != nil {
			if script == "" {
				fmt.Printf("REJECT %v\n", err)
				os.Stdout.Sync()
			}
			return
		}
		if script == "" {
			// sink：只把非法帧交给 gorilla 的读循环去判，关闭帧由它的默认处理器回声。
			// Java 侧在这条连接上观察回声，用来比对自写实现的关闭码与 reason 文本。
			conn.SetReadLimit(readLimit)
			go func() {
				for {
					if _, _, err := conn.ReadMessage(); err != nil {
						fmt.Printf("PEER-ERR %v\n", err)
						os.Stdout.Sync()
						conn.Close()
						return
					}
				}
			}()
			return
		}
		p := newPeer(conn)
		err = p.run(script)
		conn.Close()
		finished <- err
	})
	srv := &http.Server{Handler: mux}
	go func() {
		_ = srv.Serve(ln)
	}()

	if script != "" {
		select {
		case err := <-finished:
			_ = srv.Close()
			if err != nil {
				fmt.Printf("FAIL %v\n", err)
				os.Exit(1)
			}
			fmt.Println("DONE")
			return
		case <-time.After(30 * time.Second):
			fmt.Println("FAIL 服务端脚本超时")
			os.Exit(1)
		}
	}
	// 空脚本：常驻，只负责按 gorilla 的规则拒绝非法握手，由 Java 侧结束进程
	select {}
}

func watchdog(script string) {
	if script == "" {
		return
	}
	time.AfterFunc(30*time.Second, func() {
		fmt.Println("FAIL 客户端脚本超时")
		os.Exit(1)
	})
}
