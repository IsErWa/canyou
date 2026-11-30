package storage

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strconv"

	bolt "go.etcd.io/bbolt"
)

const (
	// defaultChatLimit 是全局主表（所有设备共享的真相源）的裁剪封顶，超出即从最旧淘汰。
	defaultChatLimit = 1000
	// MaxChatLimit 是全局主表封顶与设备可见条数共用的硬上限。
	MaxChatLimit = 10000
	// defaultVisibleLimit / maxVisibleLimit 是单设备本机可见条数的默认与上限，
	// 仅影响本设备的历史拉取与未读统计，不影响主表或其他设备。
	defaultVisibleLimit = 200
	maxVisibleLimit     = 10000
)

// 每设备 chatState 子桶内的标量键；长度刻意不为 8，避免与 8 字节 msgKey tombstone 混淆。
const (
	stateVisibleKey   = "!visibleLimit"
	stateLastReadKey  = "!lastRead"
	stateTombstoneVal = 1
)

type Message struct {
	ID       int64  `json:"id"`
	ClientID string `json:"clientId"`
	No       int64  `json:"no"`    // 发送方在设备名单里的主键编号，读取时映射填充，不落库
	Color    int    `json:"color"` // 发送方预设底色索引，读取时映射填充，不落库；-1 表示未设置
	Name     string `json:"name"`
	IP       string `json:"ip"`
	Time     string `json:"time"`
	Text     string `json:"text"`
}

// ChatState 是某设备对聊天主表的本地视图状态。
// VisibleLimit：本机历史拉取/显示条数；LastRead：已读水位线（本机已读的最大消息 id）；
// Unread：本次返回的历史里 id>LastRead 的条数（服务端计算，供前端徽标初值）。
type ChatState struct {
	VisibleLimit int   `json:"visibleLimit"`
	LastRead     int64 `json:"lastRead"`
	Unread       int   `json:"unread"`
}

// msgRec 是消息的落库形态；No/Color 读取时按设备资料映射填充，不落库。
type msgRec struct {
	ClientID string `json:"client_id"`
	Name     string `json:"name"`
	IP       string `json:"ip"`
	SentAt   string `json:"sent_at"`
	Body     string `json:"body"`
}

// Store 是聊天记录句柄；bbolt 句柄由包级单例共享，Store 只记录自身库路径。
type Store struct{ path string }

// Open 打开（必要时初始化）聊天库并返回句柄；门禁设备操作与聊天共享同一文件。
func Open(filename string) (*Store, error) {
	if _, err := ensure(filename); err != nil {
		return nil, err
	}
	return &Store{path: filename}, nil
}

// msgKey 把自增消息 id 编码为 8 字节大端键，保证桶内按键升序遍历等价于按 id 升序。
func msgKey(id int64) []byte {
	var k [8]byte
	binary.BigEndian.PutUint64(k[:], uint64(id))
	return k[:]
}

// pruneMessages 从最小 id 开始裁剪，仅保留最新 limit 条；cursor 在删除后失效，先收集键再删。
func pruneMessages(b *bolt.Bucket, limit int) error {
	var keys [][]byte
	c := b.Cursor()
	for k, _ := c.First(); k != nil; k, _ = c.Next() {
		keys = append(keys, append([]byte(nil), k...))
	}
	for i := 0; i < len(keys)-limit; i++ {
		if err := b.Delete(keys[i]); err != nil {
			return err
		}
	}
	return nil
}

// writeMinLive 在主表裁剪后记录最小存活消息 id，供 tombstone 越界回收；主表为空时清键。
func writeMinLive(tx *bolt.Tx) error {
	meta := tx.Bucket(metaBucket)
	msgs := tx.Bucket(msgBucket)
	if k, _ := msgs.Cursor().First(); k != nil {
		return meta.Put([]byte(metaMinLiveKey), []byte(strconv.FormatUint(binary.BigEndian.Uint64(k), 10)))
	}
	return meta.Delete([]byte(metaMinLiveKey))
}

// readMinLive 读取主表最小存活 id；未设置或损坏返回 0（表示不做 tombstone 回收）。
func readMinLive(tx *bolt.Tx) int64 {
	v := tx.Bucket(metaBucket).Get([]byte(metaMinLiveKey))
	if v == nil {
		return 0
	}
	n, _ := strconv.ParseInt(string(v), 10, 64)
	return n
}

// gcDeviceTombstones 删除某设备子桶中指向已被主表淘汰消息（id < minLive）的 tombstone。
// 数字键升序排列且均短于标量键，遇首个越界即停止；先收集后删除避免游标失效。
func gcDeviceTombstones(tx *bolt.Tx, sub *bolt.Bucket) error {
	minLive := readMinLive(tx)
	if minLive <= 0 {
		return nil
	}
	var del [][]byte
	c := sub.Cursor()
	for k, _ := c.First(); k != nil && len(k) == 8; k, _ = c.Next() {
		if int64(binary.BigEndian.Uint64(k)) < minLive {
			del = append(del, append([]byte(nil), k...))
		} else {
			break
		}
	}
	for _, k := range del {
		if err := sub.Delete(k); err != nil {
			return err
		}
	}
	return nil
}

// readDeviceState 读取设备子桶里的可见条数与已读水位线；无子桶或未设置时回落默认值。
func readDeviceState(tx *bolt.Tx, clientID string) ChatState {
	state := ChatState{VisibleLimit: defaultVisibleLimit}
	sub := tx.Bucket(chatStateBucket).Bucket([]byte(clientID))
	if sub == nil {
		return state
	}
	if v := sub.Get([]byte(stateVisibleKey)); v != nil {
		if n, err := strconv.Atoi(string(v)); err == nil && n >= 1 && n <= maxVisibleLimit {
			state.VisibleLimit = n
		}
	}
	if v := sub.Get([]byte(stateLastReadKey)); v != nil {
		state.LastRead, _ = strconv.ParseInt(string(v), 10, 64)
	}
	return state
}

// SnapshotFor 按设备视角拉取历史：跳过本设备隐藏的 tombstone，截取最新 visibleLimit 条，
// 并计算未读数。主表是所有设备共享的真相源，本方法只读取、不改动其他设备视图。
func (s *Store) SnapshotFor(clientID string) ([]Message, ChatState, error) {
	var messages []Message
	var state ChatState
	err := view(s.path, func(tx *bolt.Tx) error {
		state = readDeviceState(tx, clientID)
		hidden := map[int64]bool{}
		if sub := tx.Bucket(chatStateBucket).Bucket([]byte(clientID)); sub != nil {
			c := sub.Cursor()
			for k, _ := c.First(); k != nil; k, _ = c.Next() {
				if len(k) == 8 {
					hidden[int64(binary.BigEndian.Uint64(k))] = true
				}
			}
		}
		c := tx.Bucket(msgBucket).Cursor()
		for k, v := c.First(); k != nil; k, v = c.Next() {
			id := int64(binary.BigEndian.Uint64(k))
			if hidden[id] {
				continue
			}
			var rec msgRec
			if err := json.Unmarshal(v, &rec); err != nil {
				return err
			}
			messages = append(messages, Message{
				ID:       id,
				ClientID: rec.ClientID,
				Name:     rec.Name,
				IP:       rec.IP,
				Time:     rec.SentAt,
				Text:     rec.Body,
			})
		}
		// 用设备名单的 did→主键编号/底色标注历史消息的设备序号与头像底色；无资料时保持 0/-1
		numbers := map[string]int64{}
		colors := map[string]int{}
		dc := tx.Bucket(devBucket).Cursor()
		for k, v := dc.First(); k != nil; k, v = dc.Next() {
			var rec deviceRec
			if json.Unmarshal(v, &rec) == nil {
				numbers[string(k)] = rec.ID
				colors[string(k)] = rec.Color
			}
		}
		for i := range messages {
			messages[i].No = numbers[messages[i].ClientID]
			if color, ok := colors[messages[i].ClientID]; ok {
				messages[i].Color = color
			} else {
				messages[i].Color = -1
			}
		}
		// 截取本机可见的最新 N 条，并统计其中未读（id > 水位线）条数
		if len(messages) > state.VisibleLimit {
			messages = messages[len(messages)-state.VisibleLimit:]
		}
		for _, m := range messages {
			if m.ID > state.LastRead {
				state.Unread++
			}
		}
		return nil
	})
	if err != nil {
		return nil, ChatState{}, err
	}
	return messages, state, nil
}

// AppendMessage 写入与全局主表裁剪在同一写事务内，调用方只广播已提交的数据。
func (s *Store) AppendMessage(m Message) (Message, int, error) {
	var limit int
	err := update(s.path, func(tx *bolt.Tx) error {
		var err error
		if limit, err = readRetention(tx); err != nil {
			return err
		}
		b := tx.Bucket(msgBucket)
		id, err := b.NextSequence()
		if err != nil {
			return err
		}
		m.ID = int64(id)
		buf, err := json.Marshal(&msgRec{ClientID: m.ClientID, Name: m.Name, IP: m.IP, SentAt: m.Time, Body: m.Text})
		if err != nil {
			return err
		}
		if err = b.Put(msgKey(m.ID), buf); err != nil {
			return err
		}
		if err = pruneMessages(b, limit); err != nil {
			return err
		}
		return writeMinLive(tx)
	})
	if err != nil {
		return m, 0, err
	}
	return m, limit, nil
}

// HideMessages 把指定 id 标记为本设备隐藏（tombstone）：不校验归属，任何人的消息都可本机隐藏；
// 仅对主表中仍存在的 id 生效，顺带回收越界 tombstone；返回实际隐藏的 id（去重升序）。
func (s *Store) HideMessages(clientID string, ids []int64) ([]int64, error) {
	if clientID == "" {
		return nil, errors.New("缺少设备标识")
	}
	hidden := []int64{}
	seen := map[int64]bool{}
	err := update(s.path, func(tx *bolt.Tx) error {
		msgs := tx.Bucket(msgBucket)
		sub, err := tx.Bucket(chatStateBucket).CreateBucketIfNotExists([]byte(clientID))
		if err != nil {
			return err
		}
		for _, id := range ids {
			if id <= 0 || seen[id] {
				continue
			}
			if msgs.Get(msgKey(id)) == nil {
				continue // 主表已淘汰或从未存在的 id 静默跳过
			}
			key := msgKey(id)
			if sub.Get(key) != nil {
				continue // 本设备已隐藏，幂等跳过，不计入本次回执
			}
			if err := sub.Put(key, []byte{stateTombstoneVal}); err != nil {
				return err
			}
			seen[id] = true
			hidden = append(hidden, id)
		}
		return gcDeviceTombstones(tx, sub)
	})
	if err != nil {
		return nil, err
	}
	slices.Sort(hidden)
	return hidden, nil
}

// DeleteOwnMessages 从主表彻底删除指定 id 的消息：只保留发起设备自身的消息，
// 他人 id / 不存在的 id / 越界 id 一律静默跳过；顺带清理所有设备指向被删 id 的 tombstone。
// 返回实际删除的 id（去重升序）供调用方广播。
func (s *Store) DeleteOwnMessages(clientID string, ids []int64) ([]int64, error) {
	if clientID == "" {
		return nil, errors.New("缺少设备标识")
	}
	deleted := []int64{}
	seen := map[int64]bool{}
	err := update(s.path, func(tx *bolt.Tx) error {
		msgs := tx.Bucket(msgBucket)
		removed := map[int64]bool{}
		for _, id := range ids {
			if id <= 0 || seen[id] {
				continue
			}
			seen[id] = true
			raw := msgs.Get(msgKey(id))
			if raw == nil {
				continue // 已被淘汰或从未存在
			}
			var rec msgRec
			if err := json.Unmarshal(raw, &rec); err != nil {
				return err
			}
			if rec.ClientID != clientID {
				continue // 非本机消息，忽略
			}
			if err := msgs.Delete(msgKey(id)); err != nil {
				return err
			}
			removed[id] = true
			deleted = append(deleted, id)
		}
		if len(removed) == 0 {
			return nil
		}
		// 所有设备子桶里指向被删 id 的 tombstone 一并回收，避免残留
		state := tx.Bucket(chatStateBucket)
		if err := state.ForEachBucket(func(sub []byte) error {
			b := state.Bucket(sub)
			if b == nil {
				return nil
			}
			for id := range removed {
				if b.Get(msgKey(id)) != nil {
					if err := b.Delete(msgKey(id)); err != nil {
						return err
					}
				}
			}
			return nil
		}); err != nil {
			return err
		}
		return writeMinLive(tx)
	})
	if err != nil {
		return nil, err
	}
	slices.Sort(deleted)
	return deleted, nil
}

// SetLastRead 推进设备已读水位线（只增不减）；非法 id 静默忽略。
func (s *Store) SetLastRead(clientID string, id int64) error {
	if clientID == "" || id <= 0 {
		return nil
	}
	return update(s.path, func(tx *bolt.Tx) error {
		sub, err := tx.Bucket(chatStateBucket).CreateBucketIfNotExists([]byte(clientID))
		if err != nil {
			return err
		}
		cur, _ := strconv.ParseInt(string(sub.Get([]byte(stateLastReadKey))), 10, 64)
		if id <= cur {
			return nil
		}
		return sub.Put([]byte(stateLastReadKey), []byte(strconv.FormatInt(id, 10)))
	})
}

// SetVisibleLimit 设置本设备可见条数，仅影响本设备视图。
func (s *Store) SetVisibleLimit(clientID string, limit int) error {
	if clientID == "" {
		return errors.New("缺少设备标识")
	}
	if limit < 1 || limit > maxVisibleLimit {
		return errors.New("可见条数必须为 1–10000 的整数")
	}
	return update(s.path, func(tx *bolt.Tx) error {
		sub, err := tx.Bucket(chatStateBucket).CreateBucketIfNotExists([]byte(clientID))
		if err != nil {
			return err
		}
		if err := sub.Put([]byte(stateVisibleKey), []byte(strconv.Itoa(limit))); err != nil {
			return err
		}
		// 顺带回收本设备越界 tombstone（与 HideMessages 一致，随写操作惰性清理）
		return gcDeviceTombstones(tx, sub)
	})
}

// GlobalLimit 返回当前全局主表封顶（meta.retention），供连接时下发给前端展示。
func (s *Store) GlobalLimit() (int, error) {
	var limit int
	err := view(s.path, func(tx *bolt.Tx) error {
		var err error
		limit, err = readRetention(tx)
		return err
	})
	return limit, err
}

// SetLimit 调整全局主表封顶（所有设备共享的历史保留条数），写回 meta 并立即裁剪主表。
func (s *Store) SetLimit(limit int) (int64, error) {
	if limit < 1 || limit > MaxChatLimit {
		return 0, errors.New("保留条数必须为 1–10000 的整数")
	}
	var oldest int64
	err := update(s.path, func(tx *bolt.Tx) error {
		if err := tx.Bucket(metaBucket).Put([]byte(metaRetentionKey), []byte(strconv.Itoa(limit))); err != nil {
			return err
		}
		b := tx.Bucket(msgBucket)
		if err := pruneMessages(b, limit); err != nil {
			return err
		}
		if err := writeMinLive(tx); err != nil {
			return err
		}
		if k, _ := b.Cursor().First(); k != nil {
			oldest = int64(binary.BigEndian.Uint64(k))
		}
		return nil
	})
	if err != nil {
		return 0, err
	}
	return oldest, nil
}

// Close 释放共享句柄（路径一致时）；门禁侧后续访问会按需重开。
func (s *Store) Close() error {
	handleMu.Lock()
	defer handleMu.Unlock()
	if handle != nil && handlePath == s.path {
		err := handle.Close()
		handle = nil
		handlePath = ""
		if err != nil {
			return fmt.Errorf("关闭聊天数据库失败: %w", err)
		}
	}
	return nil
}
