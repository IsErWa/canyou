package storage

import (
	"os"
	"path/filepath"
	"sync"
	"testing"

	bolt "go.etcd.io/bbolt"
)

func TestChatStorePersistenceAndRetention(t *testing.T) {
	filename := filepath.Join(t.TempDir(), "nested", "chat.bbolt")
	store, err := Open(filename)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { store.Close() })
	for i := 0; i < 205; i++ {
		m, limit, err := store.AppendMessage(Message{ClientID: "device", Name: "测试设备", IP: "127.0.0.1", Time: "2026-01-01T00:00:00Z", Text: "保留记录"})
		if err != nil || m.ID != int64(i+1) || limit != 1000 {
			t.Fatalf("写入 %d: %+v, %d, %v", i, m, limit, err)
		}
	}
	// 主表保留全部 205 条（全局封顶 1000），但本设备默认可见 200 条 → 取最新 200 条
	history, state, err := store.SnapshotFor("device")
	if err != nil || state.VisibleLimit != 200 || len(history) != 200 || history[0].ID != 6 {
		t.Fatalf("默认本机可见裁剪失败: 数量=%d 可见=%d err=%v", len(history), state.VisibleLimit, err)
	}
	// 本机可见条数可单独调整，仅影响该设备
	if err := store.SetVisibleLimit("device", 3); err != nil {
		t.Fatal(err)
	}
	history, state, err = store.SnapshotFor("device")
	if err != nil || state.VisibleLimit != 3 || len(history) != 3 || history[0].ID != 203 {
		t.Fatalf("可见条数保存失败: 数量=%d 可见=%d err=%v", len(history), state.VisibleLimit, err)
	}
	if err := store.SetVisibleLimit("device", 0); err == nil {
		t.Fatal("接受了非法可见条数")
	}
	oldest, err := store.SetLimit(2)
	if err != nil || oldest != 204 {
		t.Fatalf("减少全局上限: %d, %v", oldest, err)
	}
	for _, n := range []int{0, -1, 10001} {
		if _, err := store.SetLimit(n); err == nil {
			t.Fatalf("接受了非法上限 %d", n)
		}
	}
	if err := store.Close(); err != nil {
		t.Fatal(err)
	}
	store, err = Open(filename)
	if err != nil {
		t.Fatal(err)
	}
	// 全局封顶降到 2 → 主表仅剩 204、205；可见条数设回 200 也只拿得到这 2 条
	_ = store.SetVisibleLimit("device", 200)
	history, _, err = store.SnapshotFor("device")
	if err != nil || len(history) != 2 || history[0].Name != "测试设备" {
		t.Fatalf("重新打开未恢复: %+v, %v", history, err)
	}
	if _, err = store.SetLimit(500); err != nil {
		t.Fatal(err)
	}
	history, _, err = store.SnapshotFor("device")
	if err != nil || len(history) != 2 {
		t.Fatal("扩大全局上限不应恢复已删除记录")
	}
}

func TestChatStoreInitializationFailures(t *testing.T) {
	root := t.TempDir()
	corrupt := filepath.Join(root, "corrupt.bbolt")
	if err := os.WriteFile(corrupt, []byte("不是 bbolt 数据库"), 0o600); err != nil {
		t.Fatal(err)
	}
	if store, err := Open(corrupt); err == nil {
		store.Close()
		t.Fatal("损坏的数据库不应被覆盖或降级")
	}
	data, err := os.ReadFile(corrupt)
	if err != nil || string(data) != "不是 bbolt 数据库" {
		t.Fatal("损坏文件已被修改")
	}
	if store, err := Open(filepath.Join(corrupt, "chat.bbolt")); err == nil {
		store.Close()
		t.Fatal("父路径不可创建时应失败")
	}
	if store, err := Open(root); err == nil {
		store.Close()
		t.Fatal("数据库路径为目录时应失败")
	}
}

// TestChatStoreConcurrentWrites 验证共享句柄下的并发写入互不丢消息、id 唯一连续；
// 旧实现由 busy_timeout 串行化，bbolt 版由 handleMu + 单写事务串行化。
func TestChatStoreConcurrentWrites(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	const writers = 20
	ids := make([]int64, writers)
	var wg sync.WaitGroup
	for i := 0; i < writers; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			m, _, err := store.AppendMessage(Message{ClientID: "device", Name: "并发设备", Text: "并发写入"})
			if err != nil {
				t.Errorf("并发写入失败: %v", err)
				return
			}
			ids[i] = m.ID
		}(i)
	}
	wg.Wait()
	seen := map[int64]bool{}
	for _, id := range ids {
		if id == 0 || seen[id] {
			t.Fatalf("消息编号重复或缺失: %v", ids)
		}
		seen[id] = true
	}
	history, _, err := store.SnapshotFor("device")
	if err != nil || len(history) != writers {
		t.Fatalf("并发写入丢失历史: 数量=%d err=%v", len(history), err)
	}
}

// TestChatStoreCorruptRecordFailsExplicitly 验证损坏的消息记录让读取明确失败而非静默吞掉。
func TestChatStoreCorruptRecordFailsExplicitly(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	if _, _, err := store.AppendMessage(Message{ClientID: "device", Name: "测试设备", Text: "正常记录"}); err != nil {
		t.Fatal(err)
	}
	// 人为写坏一条消息记录（同包直达共享句柄，绕过消息编码层）。
	if err := update(store.path, func(tx *bolt.Tx) error {
		return tx.Bucket(msgBucket).Put(msgKey(1), []byte("不是 JSON"))
	}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := store.SnapshotFor("device"); err == nil {
		t.Fatal("损坏记录不应被静默吞掉")
	}
}

// TestHideMessagesDeviceIsolation 验证删除语义改为"本机隐藏"：任何人的消息都能被本设备隐藏，
// 且只影响发起设备的视图，其他设备与主表均不受影响。
func TestHideMessagesDeviceIsolation(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	mine1, _, err := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "我的第一条"})
	if err != nil {
		t.Fatal(err)
	}
	mine2, _, err := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "我的第二条"})
	if err != nil {
		t.Fatal(err)
	}
	theirs, _, err := store.AppendMessage(Message{ClientID: "bbbbbbbb", Name: "乙", Text: "别人的"})
	if err != nil {
		t.Fatal(err)
	}
	// 混杂非法 id：0、负数、不存在的 id 应被静默跳过；别人的消息也允许本机隐藏
	hidden, err := store.HideMessages("aaaaaaaa", []int64{theirs.ID, 0, -7, 424242, mine2.ID, mine1.ID})
	if err != nil {
		t.Fatal(err)
	}
	if len(hidden) != 3 || hidden[0] != mine1.ID || hidden[1] != mine2.ID || hidden[2] != theirs.ID {
		t.Fatalf("应按 id 升序隐藏所有主表存在的消息: %v", hidden)
	}
	// 发起设备视图已清空
	if h, _, err := store.SnapshotFor("aaaaaaaa"); err != nil || len(h) != 0 {
		t.Fatalf("发起设备应看不到已隐藏消息: %+v err=%v", h, err)
	}
	// 其他设备视图不受影响（主表仍是共享真相源）
	if h, _, err := store.SnapshotFor("bbbbbbbb"); err != nil || len(h) != 3 {
		t.Fatalf("其他设备应仍看到全部消息: %+v err=%v", h, err)
	}
	// 重复隐藏同一批 id 返回空集，不报错
	if again, err := store.HideMessages("aaaaaaaa", []int64{mine1.ID, mine2.ID}); err != nil || len(again) != 0 {
		t.Fatalf("重复隐藏应返回空: %v err=%v", again, err)
	}
}

// TestReadWatermarkAndUnread 验证已读水位线与未读数：未读=本机可见且 id>水位线的条数。
func TestReadWatermarkAndUnread(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	var last Message
	for i := 0; i < 5; i++ {
		m, _, err := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "消息"})
		if err != nil {
			t.Fatal(err)
		}
		last = m
	}
	if _, state, err := store.SnapshotFor("aaaaaaaa"); err != nil || state.Unread != 5 {
		t.Fatalf("初始未读应为 5: %+v err=%v", state, err)
	}
	// 水位线推进到第 3 条 → 未读剩 2；只增不减
	if err := store.SetLastRead("aaaaaaaa", 3); err != nil {
		t.Fatal(err)
	}
	if _, state, err := store.SnapshotFor("aaaaaaaa"); err != nil || state.Unread != 2 || state.LastRead != 3 {
		t.Fatalf("水位线后未读应为 2: %+v err=%v", state, err)
	}
	if err := store.SetLastRead("aaaaaaaa", 1); err != nil {
		t.Fatal(err)
	}
	if _, state, _ := store.SnapshotFor("aaaaaaaa"); state.LastRead != 3 || state.Unread != 2 {
		t.Fatalf("水位线不应回退: %+v", state)
	}
	if err := store.SetLastRead("aaaaaaaa", last.ID); err != nil {
		t.Fatal(err)
	}
	if _, state, _ := store.SnapshotFor("aaaaaaaa"); state.Unread != 0 {
		t.Fatalf("全部已读后未读应为 0: %+v", state)
	}
}

// TestTombstoneGCOnPrune 验证主表淘汰后，越界 tombstone 会在下一次写操作时被回收。
func TestTombstoneGCOnPrune(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	// 全局封顶设小，便于淘汰旧消息推进 minLive
	if _, err := store.SetLimit(2); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 5; i++ {
		if _, _, err := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "消息"}); err != nil {
			t.Fatal(err)
		}
	}
	// 隐藏早期已被淘汰的 id（3 已被裁掉，主表剩 4、5）；隐藏仍在世的 4
	hidden, err := store.HideMessages("aaaaaaaa", []int64{3, 4})
	if err != nil {
		t.Fatal(err)
	}
	if len(hidden) != 1 || hidden[0] != 4 {
		t.Fatalf("只应隐藏主表仍存在的消息: %v", hidden)
	}
	if h, _, err := store.SnapshotFor("aaaaaaaa"); err != nil || len(h) != 1 || h[0].ID != 5 {
		t.Fatalf("隐藏 4 后应只剩 5: %+v err=%v", h, err)
	}
}

// TestDeleteOwnMessages 验证删除语义：只删自己的消息、主表真删、其他设备视图同步收敛，
// 且所有设备指向被删 id 的 tombstone 一并回收。
func TestDeleteOwnMessages(t *testing.T) {
	store, err := Open(filepath.Join(t.TempDir(), "chat.bbolt"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	mine1, _, _ := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "我的第一条"})
	theirs, _, _ := store.AppendMessage(Message{ClientID: "bbbbbbbb", Name: "乙", Text: "别人的"})
	mine2, _, _ := store.AppendMessage(Message{ClientID: "aaaaaaaa", Name: "甲", Text: "我的第二条"})
	// 乙先把甲的两条都隐藏，形成跨设备 tombstone
	if _, err := store.HideMessages("bbbbbbbb", []int64{mine1.ID, mine2.ID}); err != nil {
		t.Fatal(err)
	}
	deleted, err := store.DeleteOwnMessages("aaaaaaaa", []int64{theirs.ID, 0, -7, 424242, mine1.ID, mine2.ID, mine1.ID})
	if err != nil {
		t.Fatal(err)
	}
	if len(deleted) != 2 || deleted[0] != mine1.ID || deleted[1] != mine2.ID {
		t.Fatalf("应仅删除本机消息且去重升序: %v", deleted)
	}
	if h, _, err := store.SnapshotFor("aaaaaaaa"); err != nil || len(h) != 1 || h[0].ID != theirs.ID {
		t.Fatalf("甲视图应只剩他人消息: %+v err=%v", h, err)
	}
	if h, _, err := store.SnapshotFor("bbbbbbbb"); err != nil || len(h) != 1 || h[0].ID != theirs.ID {
		t.Fatalf("乙视图也应只剩他人消息（tombstone 应被回收）: %+v err=%v", h, err)
	}
	// 重复删除同一批 id 返回空集，不报错
	if again, err := store.DeleteOwnMessages("aaaaaaaa", []int64{mine1.ID}); err != nil || len(again) != 0 {
		t.Fatalf("重复删除应返回空: %v err=%v", again, err)
	}
}
