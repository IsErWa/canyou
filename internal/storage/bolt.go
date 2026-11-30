package storage

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	bolt "go.etcd.io/bbolt"
)

var (
	// ErrNotFound 语义等同旧实现的 sql.ErrNoRows：记录不存在（如设备未登记）。
	ErrNotFound = errors.New("记录不存在")
)

// 桶布局：meta 存 schema 版本与聊天保留条数；messages 以 8 字节大端自增 id 为键存消息；
// devices 以 did 为键存设备资料（主键 id、名称、主题、头像底色、授权时间）。
var (
	metaBucket      = []byte("meta")
	msgBucket       = []byte("messages")
	devBucket       = []byte("devices")
	dlBucket        = []byte("downloads")
	chatStateBucket = []byte("chatState")
)

const (
	metaVersionKey   = "version"
	metaRetentionKey = "retention"
	metaMinLiveKey   = "minLive" // 主表当前最小存活消息 id，用于回收越界 tombstone
	schemaVersion    = 1
	// openTimeout 对齐旧实现 busy_timeout=3000 的等待窗口，跨进程持锁时快速失败而非永久阻塞。
	openTimeout = 5 * time.Second
)

// bbolt 同进程对同一文件只能持有一个句柄；旧实现里门禁每次短连接开关、聊天长期互持句柄，
// 这里收敛为包级单例：门禁与聊天共享同一 *bbolt.DB，并发由 handleMu 串行化。
var (
	handleMu   sync.Mutex
	handle     *bolt.DB
	handlePath string
)

// ensure 返回共享句柄；首次调用或路径变化（仅测试场景）时打开目标文件，
// 并在打开后立即完成桶结构初始化与版本拦截（对齐旧实现"短连接自建表"的门禁语义）。
func ensure(filename string) (*bolt.DB, error) {
	if handle != nil {
		if handlePath == filename {
			return handle, nil
		}
		handle.Close()
		handle = nil
	}
	if err := os.MkdirAll(filepath.Dir(filename), 0o700); err != nil {
		return nil, fmt.Errorf("创建聊天记录目录失败: %w", err)
	}
	db, err := bolt.Open(filename, 0o600, &bolt.Options{Timeout: openTimeout})
	if err != nil {
		return nil, fmt.Errorf("打开聊天数据库失败: %w", err)
	}
	if err = db.Update(ensureSchema); err != nil {
		db.Close()
		return nil, fmt.Errorf("初始化聊天数据库失败: %w", err)
	}
	handle = db
	handlePath = filename
	return db, nil
}

// update 在共享句柄上执行写事务，串行于 handleMu。
func update(filename string, fn func(tx *bolt.Tx) error) error {
	handleMu.Lock()
	defer handleMu.Unlock()
	db, err := ensure(filename)
	if err != nil {
		return err
	}
	return db.Update(fn)
}

// view 在共享句柄上执行只读事务，串行于 handleMu。
func view(filename string, fn func(tx *bolt.Tx) error) error {
	handleMu.Lock()
	defer handleMu.Unlock()
	db, err := ensure(filename)
	if err != nil {
		return err
	}
	return db.View(fn)
}

// CloseAll 释放共享句柄（无论当前路径）；主要供程序退出与测试清理使用，
// 后续任何存储访问都会按需重新打开目标文件。
func CloseAll() {
	handleMu.Lock()
	defer handleMu.Unlock()
	if handle != nil {
		handle.Close()
		handle = nil
		handlePath = ""
	}
}

// ensureSchema 幂等初始化桶结构：首次建桶并写入默认保留条数；
// 元数据版本高于当前实现时拒绝打开，防止新版数据被旧程序写坏。
func ensureSchema(tx *bolt.Tx) error {
	if meta := tx.Bucket(metaBucket); meta != nil {
		ver, _ := strconv.Atoi(string(meta.Get([]byte(metaVersionKey))))
		if ver > schemaVersion {
			return errors.New("数据库版本较新，请使用新版 Canyou")
		}
	}
	meta, err := tx.CreateBucketIfNotExists(metaBucket)
	if err != nil {
		return err
	}
	if _, err = tx.CreateBucketIfNotExists(msgBucket); err != nil {
		return err
	}
	if _, err = tx.CreateBucketIfNotExists(devBucket); err != nil {
		return err
	}
	// 下载记录桶：老库打开时同样幂等补建，历史数据不受影响
	if _, err = tx.CreateBucketIfNotExists(dlBucket); err != nil {
		return err
	}
	// 聊天每设备状态子表：隐藏集合/已读水位线/本机可见条数，老库幂等补建
	if _, err = tx.CreateBucketIfNotExists(chatStateBucket); err != nil {
		return err
	}
	if meta.Get([]byte(metaVersionKey)) == nil {
		if err = meta.Put([]byte(metaVersionKey), []byte(strconv.Itoa(schemaVersion))); err != nil {
			return err
		}
	}
	if meta.Get([]byte(metaRetentionKey)) == nil {
		if err = meta.Put([]byte(metaRetentionKey), []byte(strconv.Itoa(defaultChatLimit))); err != nil {
			return err
		}
	}
	if _, err = readRetention(tx); err != nil {
		return err
	}
	return nil
}

// readRetention 读取并校验聊天保留条数，损坏即报错，与旧实现语义一致。
func readRetention(tx *bolt.Tx) (int, error) {
	limit, err := strconv.Atoi(string(tx.Bucket(metaBucket).Get([]byte(metaRetentionKey))))
	if err != nil || limit < 1 || limit > MaxChatLimit {
		return 0, errors.New("聊天记录保留设置损坏")
	}
	return limit, nil
}
