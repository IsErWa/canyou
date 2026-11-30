package chat

import (
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"Canyou/internal/storage"

	"github.com/gorilla/websocket"
)

func newChatTestServer(t *testing.T) (*Manager, *httptest.Server) {
	t.Helper()
	// 管理器显式用临时库；再隔离全局 LOCALAPPDATA，防止任何走 config.DatabasePath()
	// 的设备名单操作（如改名补登）漏写真实库
	t.Setenv("LOCALAPPDATA", t.TempDir())
	manager := NewManager(filepath.Join(t.TempDir(), "chat.bbolt"))
	server := httptest.NewServer(http.HandlerFunc(manager.ServeWebSocket))
	t.Cleanup(func() { manager.Disable(); server.Close() })
	return manager, server
}

func readChatEvent(t *testing.T, c *websocket.Conn, kind string) chatEvent {
	t.Helper()
	c.SetReadDeadline(time.Now().Add(8 * time.Second))
	var event chatEvent
	if err := c.ReadJSON(&event); err != nil {
		t.Fatal(err)
	}
	if event.Type != kind {
		t.Fatalf("预期 %s，收到 %+v", kind, event)
	}
	return event
}

func readChatPresence(t *testing.T, c *websocket.Conn, action, id string, count int) chatEvent {
	t.Helper()
	event := readChatEvent(t, c, "presence")
	if event.Action != action || event.ClientID != id || len(event.Devices) != count || event.Name == "" || event.IP != "127.0.0.1" {
		t.Fatalf("在线状态错误: %+v", event)
	}
	if _, err := time.Parse(time.RFC3339Nano, event.Time); err != nil {
		t.Fatal("系统提示缺少有效时间")
	}
	seen := make(map[string]bool)
	for _, device := range event.Devices {
		if device.ClientID == "" || seen[device.ClientID] || device.Name == "" || device.IP != "127.0.0.1" {
			t.Fatalf("在线列表身份错误: %+v", event.Devices)
		}
		seen[device.ClientID] = true
	}
	if seen[id] != (action == "joined") {
		t.Fatalf("加入或离开未同步到在线列表: %+v", event)
	}
	return event
}

func connectChat(t *testing.T, endpoint, name string) (*websocket.Conn, chatEvent, []storage.Message) {
	t.Helper()
	header := http.Header{"Origin": []string{endpoint}, "X-Forwarded-For": []string{"8.8.8.8"}}
	c, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(endpoint, "http")+"/ws/chat?name="+url.QueryEscape(name), header)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	welcome := readChatEvent(t, c, "welcome")
	var history []storage.Message
	for {
		var event chatEvent
		if err := c.ReadJSON(&event); err != nil {
			t.Fatal(err)
		}
		if event.Type == "ready" {
			break
		}
		if event.Type != "history" {
			t.Fatalf("历史加载乱序: %+v", event)
		}
		history = append(history, event.Messages...)
	}
	joined := readChatPresence(t, c, "joined", welcome.ClientID, len(welcome.Devices))
	if !reflect.DeepEqual(joined.Devices, welcome.Devices) {
		t.Fatal("初始在线快照与加入事件不一致")
	}
	return c, welcome, history
}

func TestChatBroadcastRenameRetentionAndRestart(t *testing.T) {
	manager, server := newChatTestServer(t)
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	a, wa, _ := connectChat(t, server.URL, "电脑")
	b, wb, _ := connectChat(t, server.URL, "电脑")
	readChatPresence(t, a, "joined", wb.ClientID, 2)
	if wa.ClientID == wb.ClientID || wa.IP != "127.0.0.1" || wb.IP != wa.IP {
		t.Fatalf("身份或 IP 识别错误: %+v %+v", wa, wb)
	}
	for i := 0; i < 3; i++ {
		if err := a.WriteJSON(chatInput{Type: "message", Text: "你好 <script>alert(1)</script>"}); err != nil {
			t.Fatal(err)
		}
		ea, eb := readChatEvent(t, a, "message"), readChatEvent(t, b, "message")
		if ea.Message.ID != eb.Message.ID || ea.Message.Name != "电脑" || ea.Message.ClientID != wa.ClientID {
			t.Fatal("广播或本人回显错误")
		}
	}
	a.WriteJSON(chatInput{Type: "rename", Name: "新名称"})
	readChatEvent(t, a, "renamed")
	readChatEvent(t, b, "renamed")
	a.WriteJSON(chatInput{Type: "message", Text: "改名后的消息"})
	if event := readChatEvent(t, a, "message"); event.Message.Name != "新名称" {
		t.Fatal("改名未生效")
	}
	readChatEvent(t, b, "message")
	b.WriteJSON(chatInput{Type: "retention", Limit: 2})
	ea, eb := readChatEvent(t, a, "settings"), readChatEvent(t, b, "settings")
	if ea.Limit != 2 || ea.OldestID != 3 || ea.OldestID != eb.OldestID {
		t.Fatal("全局保留边界未同步")
	}
	manager.Disable()
	var event chatEvent
	err := a.ReadJSON(&event)
	var closed *websocket.CloseError
	if !errors.As(err, &closed) || closed.Code != chatDisabledCode {
		t.Fatalf("关闭未发送专用关闭码: %v", err)
	}
	if manager.Enabled() {
		t.Fatal("消息未关闭")
	}
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	_, welcome, history := connectChat(t, server.URL, "恢复设备")
	if welcome.Limit != 2 || len(history) != 2 || history[0].Name != "电脑" || history[1].Name != "新名称" {
		t.Fatalf("历史或设置未恢复: %+v %+v", welcome, history)
	}
}

func TestChatPresenceLifecycle(t *testing.T) {
	manager, server := newChatTestServer(t)
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	a, wa, history := connectChat(t, server.URL, "同名设备")
	if len(wa.Devices) != 1 || wa.Devices[0].ClientID != wa.ClientID || len(history) != 0 {
		t.Fatal("首个连接的在线快照或历史错误")
	}
	b, wb, history := connectChat(t, server.URL, "同名设备")
	joined := readChatPresence(t, a, "joined", wb.ClientID, 2)
	if len(history) != 0 || !reflect.DeepEqual(joined.Devices, wb.Devices) || wa.ClientID == wb.ClientID {
		t.Fatal("同名同 IP 连接被合并，或系统提示被保存为历史")
	}
	if err := b.WriteJSON(chatInput{Type: "rename", Name: "改名后的手机", RequestID: "rename"}); err != nil {
		t.Fatal(err)
	}
	for _, client := range []*websocket.Conn{a, b} {
		event := readChatEvent(t, client, "renamed")
		if event.RequestID != "rename" || len(event.Devices) != 2 {
			t.Fatalf("改名后未同步在线列表: %+v", event)
		}
		for _, device := range event.Devices {
			if device.ClientID == wb.ClientID && device.Name != "改名后的手机" {
				t.Fatal("在线列表保留了旧名称")
			}
		}
	}
	if err := b.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, "离开"), time.Now().Add(time.Second)); err != nil {
		t.Fatal(err)
	}
	left := readChatPresence(t, a, "left", wb.ClientID, 1)
	if left.Name != "改名后的手机" || left.Devices[0].ClientID != wa.ClientID {
		t.Fatal("离开提醒未使用最新设备身份")
	}
	b.Close()
	c, wc, history := connectChat(t, server.URL, "异常断开设备")
	if len(history) != 0 {
		t.Fatal("连接、改名、离开提示不应写入历史")
	}
	readChatPresence(t, a, "joined", wc.ClientID, 2)
	c.Close()
	readChatPresence(t, a, "left", wc.ClientID, 1)
	// 用户消息作为事件屏障，严格检查没有重复的加入或离开提醒。
	if err := a.WriteJSON(chatInput{Type: "message", Text: "唯一需要持久化的消息"}); err != nil {
		t.Fatal(err)
	}
	if event := readChatEvent(t, a, "message"); event.Message.ID != 1 {
		t.Fatal("系统提醒占用了消息序号")
	}
	manager.Disable()
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	_, welcome, history := connectChat(t, server.URL, "重连")
	if len(welcome.Devices) != 1 || len(history) != 1 || history[0].Text != "唯一需要持久化的消息" {
		t.Fatal("重启后存在陈旧在线设备或系统提示历史")
	}
}

func TestChatSlowClientsPublishLeaveOnce(t *testing.T) {
	client := func(id string, capacity int) *chatClient {
		c := &chatClient{id: id, name: id, ip: "127.0.0.1", send: make(chan chatEvent, capacity)}
		// 仅验证事件循环队列；此处没有网络连接，跳过网络关闭。
		c.stopOnce.Do(func() {})
		return c
	}
	observer, slow, cascading := client("observer", 8), client("slow", 1), client("cascading", 1)
	room := &chatRoom{clients: map[*chatClient]bool{observer: true, slow: true, cascading: true}}
	slow.send <- chatEvent{Type: "occupied"}
	room.broadcast(chatEvent{Type: "message"})
	room.flushDepartures()
	if len(room.clients) != 1 || !room.clients[observer] || len(room.departures) != 0 {
		t.Fatal("慢连接级联移除未完成")
	}
	if event := <-observer.send; event.Type != "message" {
		t.Fatal("慢连接离开事件超越了原广播事件")
	}
	for _, id := range []string{"slow", "cascading"} {
		event := <-observer.send
		if event.Type != "presence" || event.Action != "left" || event.ClientID != id {
			t.Fatalf("慢连接离开事件错误: %+v", event)
		}
		if id == "cascading" && (len(event.Devices) != 1 || event.Devices[0].ClientID != observer.id) {
			t.Fatal("级联断开后在线快照未收敛")
		}
	}
	room.remove(slow)
	room.remove(cascading)
	room.flushDepartures()
	if len(observer.send) != 0 {
		t.Fatal("重复移除产生了重复离开提醒")
	}
}

func TestChatValidationAndAvailability(t *testing.T) {
	manager, server := newChatTestServer(t)
	endpoint := "ws" + strings.TrimPrefix(server.URL, "http") + "/ws/chat?name=PC"
	_, response, err := websocket.DefaultDialer.Dial(endpoint, http.Header{"Origin": []string{server.URL}})
	if err == nil || response.StatusCode != http.StatusForbidden {
		t.Fatal("关闭状态允许握手")
	}
	response.Body.Close()
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	for _, origin := range []string{"https://evil.example", "", server.URL + "/spoof", strings.Replace(server.URL, "http:", "https:", 1)} {
		_, response, err = websocket.DefaultDialer.Dial(endpoint, http.Header{"Origin": []string{origin}})
		if err == nil || response.StatusCode != http.StatusForbidden {
			t.Fatalf("接受了不合法 Origin: %q", origin)
		}
		response.Body.Close()
	}
	c, _, _ := connectChat(t, server.URL, "测试")
	for _, input := range []chatInput{
		{Type: "message", Text: "  \n "}, {Type: "message", Text: strings.Repeat("字", 2001)},
		{Type: "rename", Name: "\n"}, {Type: "rename", Name: strings.Repeat("字", 33)},
		{Type: "retention", Limit: 0}, {Type: "retention", Limit: 10001}, {Type: "unknown"},
	} {
		c.WriteJSON(input)
		readChatEvent(t, c, "error")
	}
	c.WriteMessage(websocket.TextMessage, []byte(`{"type":"retention","limit":1.5}`))
	readChatEvent(t, c, "error")
	c.WriteMessage(websocket.BinaryMessage, []byte("不支持二进制"))
	readChatEvent(t, c, "error")
	c.WriteMessage(websocket.TextMessage, []byte(strings.Repeat("x", 17000)))
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, _, err := c.ReadMessage(); err == nil {
		t.Fatal("超大帧未被拒绝")
	}
}

func TestChatHistoryThenLiveOrdering(t *testing.T) {
	manager, server := newChatTestServer(t)
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	a, _, _ := connectChat(t, server.URL, "发送端")
	var send sync.WaitGroup
	send.Add(1)
	go func() {
		defer send.Done()
		for i := 0; i < 30; i++ {
			if err := a.WriteJSON(chatInput{Type: "message", Text: "顺序测试"}); err != nil {
				return
			}
		}
	}()
	b, _, history := connectChat(t, server.URL, "接收端")
	messages := append([]storage.Message(nil), history...)
	for len(messages) < 30 {
		event := readChatEvent(t, b, "message")
		messages = append(messages, *event.Message)
	}
	send.Wait()
	for i, message := range messages {
		if message.ID != int64(i+1) {
			t.Fatalf("历史和实时消息重复或遗漏: %d %+v", i, message)
		}
	}
}

func TestChatHistoryBatches(t *testing.T) {
	manager, server := newChatTestServer(t)
	store, err := storage.Open(manager.path)
	if err != nil {
		t.Fatal(err)
	}
	// 直接在临时库准备跨三批历史，避免多次落盘使测试变慢。
	if _, err := store.SetLimit(300); err != nil {
		t.Fatal(err)
	}
	// 该连接用固定设备指纹，预先把它本机可见条数抬到 300，确保 250 条历史跨三批下发
	const historyDid = "deadbeefdeadbeef"
	if err := store.SetVisibleLimit(historyDid, 300); err != nil {
		t.Fatal(err)
	}
	for i := 1; i <= 250; i++ {
		if _, _, err := store.AppendMessage(storage.Message{ClientID: "old", Name: "历史设备", IP: "127.0.0.1", Time: "2026-01-01T00:00:00Z", Text: fmt.Sprintf("历史 %d", i)}); err != nil {
			t.Fatal(err)
		}
	}
	if err := store.Close(); err != nil {
		t.Fatal(err)
	}
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	c, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/ws/chat?id="+historyDid+"&name=PC", http.Header{"Origin": []string{server.URL}})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	if welcome := readChatEvent(t, c, "welcome"); welcome.Limit != 300 {
		t.Fatal("历史快照上限错误")
	}
	var previous int64
	for _, count := range []int{100, 100, 50} {
		event := readChatEvent(t, c, "history")
		if len(event.Messages) != count {
			t.Fatalf("历史分批错误: %d", len(event.Messages))
		}
		for _, m := range event.Messages {
			if m.ID != previous+1 {
				t.Fatal("历史排序或去重错误")
			}
			previous = m.ID
		}
	}
	readChatEvent(t, c, "ready")
	joined := readChatEvent(t, c, "presence")
	if joined.Action != "joined" || len(joined.Devices) != 1 {
		t.Fatal("历史加载完成后缺少在线状态")
	}
	peer, welcome, _ := connectChat(t, server.URL, "旁观设备")
	readChatPresence(t, c, "joined", welcome.ClientID, 2)
	// 写失败→error 事件的注入原依赖 SQL trigger，bbolt 无对应物；损坏路径由 storage 层测试覆盖，
	// 这里用下一条有效消息验证编号延续（251）与广播路径。
	c.WriteJSON(chatInput{Type: "message", Text: "成功消息", RequestID: "ok"})
	readChatEvent(t, c, "message")
	if message := readChatEvent(t, peer, "message"); message.Message.Text != "成功消息" || message.Message.ID != 251 {
		t.Fatal("消息广播或编号延续错误")
	}
}

func TestChatConcurrentToggle(t *testing.T) {
	manager, server := newChatTestServer(t)
	endpoint := "ws" + strings.TrimPrefix(server.URL, "http") + "/ws/chat?name=PC"
	for round := 0; round < 3; round++ {
		if err := manager.Enable(); err != nil {
			t.Fatal(err)
		}
		var attempts sync.WaitGroup
		for i := 0; i < 8; i++ {
			attempts.Add(1)
			go func() {
				defer attempts.Done()
				dialer := websocket.Dialer{HandshakeTimeout: 3 * time.Second}
				c, resp, err := dialer.Dial(endpoint, http.Header{"Origin": []string{server.URL}})
				if err == nil {
					c.SetReadDeadline(time.Now().Add(5 * time.Second))
					for {
						if _, _, err := c.ReadMessage(); err != nil {
							break
						}
					}
					c.Close()
				} else if resp != nil {
					resp.Body.Close()
				}
			}()
		}
		manager.Disable()
		attempts.Wait()
		if manager.Enabled() {
			t.Fatal("并发握手后关闭状态错误")
		}
	}
}

// TestChatHideProtocol 校验本机隐藏语义：hide 不校验归属、仅回执发起设备、不广播、不删主表；
// 空列表与条数超限按错误返回；read/visible 仅作用于发起设备。
func TestChatHideProtocol(t *testing.T) {
	manager, server := newChatTestServer(t)
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	a, wa, _ := connectChat(t, server.URL, "甲")
	b, wb, _ := connectChat(t, server.URL, "乙")
	readChatPresence(t, a, "joined", wb.ClientID, 2) // 吞掉乙加入的广播，保持读序对齐
	if err := a.WriteJSON(chatInput{Type: "message", Text: "待隐藏", RequestID: "m1"}); err != nil {
		t.Fatal(err)
	}
	sent := readChatEvent(t, a, "message")
	readChatEvent(t, b, "message") // 乙同步收到
	if sent.Message.ClientID != wa.ClientID {
		t.Fatalf("回显归属错误: %+v", sent)
	}

	// 空与超限校验先于存储访问
	if err := b.WriteJSON(chatInput{Type: "hide", IDs: nil, RequestID: "d1"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, b, "error")
	oversize := make([]int64, 201)
	for i := range oversize {
		oversize[i] = sent.Message.ID
	}
	if err := b.WriteJSON(chatInput{Type: "hide", IDs: oversize, RequestID: "d2"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, b, "error")

	// 甲隐藏刚收到的消息：仅回执甲，不广播给乙
	if err := a.WriteJSON(chatInput{Type: "hide", IDs: []int64{sent.Message.ID}, RequestID: "d3"}); err != nil {
		t.Fatal(err)
	}
	hiddenA := readChatEvent(t, a, "hidden")
	if hiddenA.RequestID != "d3" || len(hiddenA.IDs) != 1 || hiddenA.IDs[0] != sent.Message.ID {
		t.Fatalf("隐藏回执错误: %+v", hiddenA)
	}
	// 乙随后发消息：乙、甲各自的下一条都是 message，证明隐藏未泄漏为广播
	if err := b.WriteJSON(chatInput{Type: "message", Text: "第二条", RequestID: "m2"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, b, "message")
	readChatEvent(t, a, "message")

	// visible：本机可见条数仅回执发起方，不广播
	if err := b.WriteJSON(chatInput{Type: "visible", Limit: 100, RequestID: "v1"}); err != nil {
		t.Fatal(err)
	}
	ve := readChatEvent(t, b, "visible")
	if ve.VisibleLimit != 100 || ve.RequestID != "v1" {
		t.Fatalf("可见条数回执错误: %+v", ve)
	}
	// read：水位线上报成功无广播事件；随后再发一个 visible 确认乙连接仍健康（无 error）
	if err := b.WriteJSON(chatInput{Type: "read", LastID: sent.Message.ID, RequestID: "rd1"}); err != nil {
		t.Fatal(err)
	}
	if err := b.WriteJSON(chatInput{Type: "visible", Limit: 200, RequestID: "v2"}); err != nil {
		t.Fatal(err)
	}
	if got := readChatEvent(t, b, "visible"); got.VisibleLimit != 200 {
		t.Fatalf("read 后连接异常: %+v", got)
	}

	// 新设备重连仍能看到被甲隐藏的原消息：主表是共享真相源，本机隐藏不删数据
	_, _, history := connectChat(t, server.URL, "丙")
	found := false
	for _, m := range history {
		if m.ID == sent.Message.ID {
			found = true
		}
	}
	if !found {
		t.Fatalf("主表不应因本机隐藏而删除消息: %+v", history)
	}
}

// TestChatDeleteProtocol 校验删除语义：delete 只删自己的消息、主表真删并向所有设备广播；
// 他人 id / 空列表 / 超限一律按错误返回。
func TestChatDeleteProtocol(t *testing.T) {
	manager, server := newChatTestServer(t)
	if err := manager.Enable(); err != nil {
		t.Fatal(err)
	}
	a, wa, _ := connectChat(t, server.URL, "甲")
	b, wb, _ := connectChat(t, server.URL, "乙")
	readChatPresence(t, a, "joined", wb.ClientID, 2)
	if err := a.WriteJSON(chatInput{Type: "message", Text: "待删除", RequestID: "m1"}); err != nil {
		t.Fatal(err)
	}
	sentA := readChatEvent(t, a, "message")
	readChatEvent(t, b, "message")
	if sentA.Message.ClientID != wa.ClientID {
		t.Fatalf("回显归属错误: %+v", sentA)
	}

	// 空列表与条数超限按错误返回
	if err := a.WriteJSON(chatInput{Type: "delete", IDs: nil, RequestID: "d1"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, a, "error")
	oversize := make([]int64, 201)
	for i := range oversize {
		oversize[i] = sentA.Message.ID
	}
	if err := a.WriteJSON(chatInput{Type: "delete", IDs: oversize, RequestID: "d2"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, a, "error")

	// 乙无权删除甲的消息：无匹配 id，回执 error
	if err := b.WriteJSON(chatInput{Type: "delete", IDs: []int64{sentA.Message.ID}, RequestID: "d3"}); err != nil {
		t.Fatal(err)
	}
	readChatEvent(t, b, "error")

	// 甲删除自己刚发出的消息：主表真删，广播 deleted 至所有设备
	if err := a.WriteJSON(chatInput{Type: "delete", IDs: []int64{sentA.Message.ID}, RequestID: "d4"}); err != nil {
		t.Fatal(err)
	}
	deletedA := readChatEvent(t, a, "deleted")
	if deletedA.RequestID != "d4" || len(deletedA.IDs) != 1 || deletedA.IDs[0] != sentA.Message.ID {
		t.Fatalf("删除回执错误: %+v", deletedA)
	}
	deletedB := readChatEvent(t, b, "deleted")
	if len(deletedB.IDs) != 1 || deletedB.IDs[0] != sentA.Message.ID {
		t.Fatalf("删除未广播至其他设备: %+v", deletedB)
	}

	// 新设备重连不应再看到被删消息
	_, _, history := connectChat(t, server.URL, "丙")
	for _, m := range history {
		if m.ID == sentA.Message.ID {
			t.Fatalf("主表应已彻底删除该消息: %+v", history)
		}
	}
}
