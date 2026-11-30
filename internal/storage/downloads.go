package storage

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"strconv"
	"time"

	bolt "go.etcd.io/bbolt"
)

// 下载记录按设备指纹（did）分桶持久化：每个设备只写、只查自己的记录。
// 顶层 downloads 桶下每设备一个子桶，条目以子桶自增 id（8 字节大端）为键；
// 子桶内 "!" 前缀键存该设备的保留条数（与数字键天然不冲突）。dlBucket 定义在 bolt.go。

const (
	dlRetentionKey   = "!retention"
	dlDefaultView    = 200 // 面板单次拉取条数
	dlMaxView        = 500
	dlMaxRetention   = 100000
	previewMergeSpan = 5 * time.Minute // 同文件预览在窗口内合并为一条，避免 Range 续传刷屏
)

// Download 是一条下载记录。Kind: file 单文件下载 / zip 打包下载 / preview 预览打开；
// Count 对 zip 是文件数，对 preview 是合并的访问次数；Total 为声明大小，Bytes 为实际传输字节。
// Status 三态：running 传输中（Begin 时落库）、done 已完成、aborted 已中断。
// Files 保存 zip 条目明细（含文件大小与修改时间）或单文件项，前端点击时展开为小弹窗。
type Download struct {
	ID      int64          `json:"id"`
	Kind    string         `json:"kind"`
	Name    string         `json:"name"`
	Files   []DownloadFile `json:"files,omitempty"`
	Count   int            `json:"count"`
	Total   int64          `json:"total"`
	Bytes   int64          `json:"bytes"`
	Started string         `json:"started"`
	Ended   string         `json:"ended"`
	Status  string         `json:"status"`
}

// DownloadFile 是打包/单文件记录里的每一项文件明细。
type DownloadFile struct {
	Name     string `json:"name"`
	Size     int64  `json:"size"`
	Modified string `json:"modified,omitempty"` // RFC3339Nano，前端格式化为本地时间
}

func (d Download) validKind() bool {
	return d.Kind == "file" || d.Kind == "zip" || d.Kind == "preview"
}

// dlPath 设备操作统一走聊天库路径（共享 bbolt 单例句柄）。
func dlPath() (string, error) { return deviceDBPath() }

// StartDownload 在传输发起时立刻插入一条 running 记录，返回带 ID 的记录供后续 FinishDownload 更新。
// 记录保留条数在插入后立即按设备上限裁剪。
func StartDownload(did string, record Download) (Download, error) {
	if did == "" || !record.validKind() {
		return record, errors.New("下载记录参数非法")
	}
	record.Status = "running"
	record.Ended = ""
	if record.Count == 0 {
		record.Count = len(record.Files)
	}
	err := withDL(func(tx *bolt.Tx) error {
		bucket, err := tx.Bucket(dlBucket).CreateBucketIfNotExists([]byte(did))
		if err != nil {
			return err
		}
		id, err := bucket.NextSequence()
		if err != nil {
			return err
		}
		record.ID = int64(id)
		buf, err := json.Marshal(record)
		if err != nil {
			return err
		}
		if err = bucket.Put(msgKey(record.ID), buf); err != nil {
			return err
		}
		return pruneDownloads(bucket)
	})
	if err != nil {
		return Download{}, err
	}
	return record, nil
}

// FinishDownload 在传输结束时把 running 记录改写为 done/aborted；preview 类型若与最近
// 一条同文件预览在合并窗口内则并入历史条目，删除当前 running 记录。
// 若目标 ID 不存在（清空/裁剪后消失）视为无操作，返回 nil。
func FinishDownload(did string, id int64, ended string, bytes, total int64, status string) error {
	if did == "" || id <= 0 {
		return errors.New("下载记录参数非法")
	}
	if status != "done" && status != "aborted" {
		status = "done"
	}
	return withDL(func(tx *bolt.Tx) error {
		bucket := tx.Bucket(dlBucket).Bucket([]byte(did))
		if bucket == nil {
			return nil
		}
		key := msgKey(id)
		raw := bucket.Get(key)
		if raw == nil {
			return nil // 已被清空或裁剪淘汰，忽略
		}
		var record Download
		if err := json.Unmarshal(raw, &record); err != nil {
			return err
		}
		if record.Kind == "preview" && status == "done" {
			if existing, existingKey, err := recentPreview(bucket, record); err != nil {
				return err
			} else if existing != nil {
				existing.Bytes += bytes
				existing.Total += total
				existing.Count++
				existing.Ended = ended
				buf, err := json.Marshal(existing)
				if err != nil {
					return err
				}
				if err := bucket.Put(existingKey, buf); err != nil {
					return err
				}
				return bucket.Delete(key)
			}
		}
		record.Ended = ended
		record.Bytes = bytes
		record.Total = total
		record.Status = status
		buf, err := json.Marshal(record)
		if err != nil {
			return err
		}
		return bucket.Put(key, buf)
	})
}

// AppendDownload 保留给测试与冷启动脚本使用：直接落一条已完成记录（无 running 阶段），
// preview 若在合并窗口内仍会与最近一条同文件预览合并。
func AppendDownload(did string, record Download) (Download, error) {
	if did == "" || !record.validKind() {
		return record, errors.New("下载记录参数非法")
	}
	if record.Status == "" {
		record.Status = "done"
	}
	if record.Count == 0 {
		record.Count = len(record.Files)
	}
	err := withDL(func(tx *bolt.Tx) error {
		bucket, err := tx.Bucket(dlBucket).CreateBucketIfNotExists([]byte(did))
		if err != nil {
			return err
		}
		if record.Kind == "preview" && record.Status == "done" {
			if existing, key, err := recentPreview(bucket, record); err != nil {
				return err
			} else if existing != nil {
				existing.Bytes += record.Bytes
				existing.Total += record.Total
				existing.Count++
				existing.Ended = record.Ended
				buf, err := json.Marshal(existing)
				if err != nil {
					return err
				}
				return bucket.Put(key, buf)
			}
		}
		id, err := bucket.NextSequence()
		if err != nil {
			return err
		}
		record.ID = int64(id)
		buf, err := json.Marshal(record)
		if err != nil {
			return err
		}
		if err = bucket.Put(msgKey(record.ID), buf); err != nil {
			return err
		}
		return pruneDownloads(bucket)
	})
	if err != nil {
		return Download{}, err
	}
	return record, nil
}

// recentPreview 从最新条目向后探测，寻找可合并的同文件预览记录；跳过非数字键（如 "!retention"）
// 与自身/未完成记录，仅返回已 done 的历史条目用于合并。
func recentPreview(bucket *bolt.Bucket, record Download) (*Download, []byte, error) {
	c := bucket.Cursor()
	scanned := 0
	for k, v := c.Last(); k != nil; k, v = c.Prev() {
		if len(k) != 8 {
			continue
		}
		if binary.BigEndian.Uint64(k) == uint64(record.ID) {
			continue // 跳过自身
		}
		if scanned++; scanned > 8 {
			break
		}
		var candidate Download
		if json.Unmarshal(v, &candidate) != nil {
			continue
		}
		if candidate.Kind != "preview" || candidate.Name != record.Name || candidate.Status != "done" {
			continue
		}
		ended, err1 := time.Parse(time.RFC3339Nano, candidate.Ended)
		started, err2 := time.Parse(time.RFC3339Nano, record.Started)
		if err1 != nil || err2 != nil || started.Sub(ended) > previewMergeSpan {
			return nil, nil, nil // 记录乱序或超窗：不再向前探测
		}
		clone := candidate
		return &clone, append([]byte(nil), k...), nil
	}
	return nil, nil, nil
}

// pruneDownloads 按设备保留条数淘汰最旧记录；0 或非法值表示不自动删除。
// 条数从同一事务的桶内直读，绝不可回调 GetDownloadRetention——其会再次抢 handleMu 造成死锁。
func pruneDownloads(bucket *bolt.Bucket) error {
	raw := bucket.Get([]byte(dlRetentionKey))
	limit := 0
	if raw != nil {
		limit, _ = strconv.Atoi(string(raw))
	}
	if limit <= 0 {
		return nil
	}
	var keys [][]byte
	c := bucket.Cursor()
	for k, _ := c.First(); k != nil; k, _ = c.Next() {
		if len(k) != 8 {
			continue
		}
		keys = append(keys, append([]byte(nil), k...))
	}
	for i := 0; i < len(keys)-limit; i++ {
		if err := bucket.Delete(keys[i]); err != nil {
			return err
		}
	}
	return nil
}

// LoadDownloads 返回设备最近的下载记录，按时间倒序（最新在前）。
func LoadDownloads(did string, limit int) ([]Download, error) {
	if limit <= 0 || limit > dlMaxView {
		limit = dlDefaultView
	}
	var records []Download
	err := viewDL(func(tx *bolt.Tx) error {
		bucket := tx.Bucket(dlBucket).Bucket([]byte(did))
		if bucket == nil {
			return nil
		}
		c := bucket.Cursor()
		for k, v := c.Last(); k != nil; k, v = c.Prev() {
			if len(k) != 8 {
				continue // 跳过 "!retention" 等非记录键（其字节值大于 8 字节数字键）
			}
			if len(records) >= limit {
				break
			}
			var record Download
			if err := json.Unmarshal(v, &record); err != nil {
				return err
			}
			records = append(records, record)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	return records, nil
}

// SetDownloadRetention 设置设备保留条数，0 表示不自动删除；立即按新上限裁剪。
func SetDownloadRetention(did string, limit int) error {
	if limit < 0 || limit > dlMaxRetention {
		return errors.New("保留条数必须为 0–100000 的整数（0 为不自动删除）")
	}
	return withDL(func(tx *bolt.Tx) error {
		parent := tx.Bucket(dlBucket)
		bucket, err := parent.CreateBucketIfNotExists([]byte(did))
		if err != nil {
			return err
		}
		if err = bucket.Put([]byte(dlRetentionKey), []byte(strconv.Itoa(limit))); err != nil {
			return err
		}
		return pruneDownloads(bucket)
	})
}

// GetDownloadRetention 读取设备保留条数；未设置返回 0（不自动删除）。
func GetDownloadRetention(did string) (int, error) {
	limit := 0
	err := viewDL(func(tx *bolt.Tx) error {
		bucket := tx.Bucket(dlBucket).Bucket([]byte(did))
		if bucket == nil {
			return nil
		}
		raw := bucket.Get([]byte(dlRetentionKey))
		if raw != nil {
			parsed, err := strconv.Atoi(string(raw))
			if err != nil || parsed < 0 {
				return errors.New("下载保留条数设置损坏")
			}
			limit = parsed
		}
		return nil
	})
	return limit, err
}

// ClearDownloads 清空设备全部下载记录（保留条数设置不动），返回删除条数。
func ClearDownloads(did string) (int, error) {
	removed := 0
	err := withDL(func(tx *bolt.Tx) error {
		parent := tx.Bucket(dlBucket)
		bucket := parent.Bucket([]byte(did))
		if bucket == nil {
			return nil
		}
		var keys [][]byte
		if err := bucket.ForEach(func(k, _ []byte) error {
			if len(k) == 8 {
				keys = append(keys, append([]byte(nil), k...))
			}
			return nil
		}); err != nil {
			return err
		}
		for _, k := range keys {
			if err := bucket.Delete(k); err != nil {
				return err
			}
			removed++
		}
		return nil
	})
	return removed, err
}

// DeleteDownloads 按 id 选择性删除本设备下载记录，返回实际删除条数。
// 仍在传输中的 running 记录一律跳过（进行中的下载不允许删除）；
// 目标 id 不存在（已清空/淘汰）视为无操作，静默忽略。
func DeleteDownloads(did string, ids []int64) (int, error) {
	if did == "" || len(ids) == 0 {
		return 0, nil
	}
	removed := 0
	err := withDL(func(tx *bolt.Tx) error {
		parent := tx.Bucket(dlBucket)
		if parent == nil {
			return nil
		}
		bucket := parent.Bucket([]byte(did))
		if bucket == nil {
			return nil
		}
		for _, id := range ids {
			if id <= 0 {
				continue
			}
			key := msgKey(id)
			raw := bucket.Get(key)
			if raw == nil {
				continue
			}
			var record Download
			if json.Unmarshal(raw, &record) != nil {
				continue
			}
			if record.Status == "running" {
				continue // 进行中的记录不可删除
			}
			if err := bucket.Delete(key); err != nil {
				return err
			}
			removed++
		}
		return nil
	})
	return removed, err
}

// MarkStaleRunning 把所有设备里残留的 running 记录改写为 aborted：进程重启前未收尾的
// 传输不可能再被更新，前端会一直显示"下载中"直到下次轮询超时。服务启动时调用一次。
func MarkStaleRunning() error {
	return withDL(func(tx *bolt.Tx) error {
		parent := tx.Bucket(dlBucket)
		if parent == nil {
			return nil
		}
		return parent.ForEachBucket(func(did []byte) error {
			bucket := parent.Bucket(did)
			if bucket == nil {
				return nil
			}
			c := bucket.Cursor()
			for k, v := c.First(); k != nil; k, v = c.Next() {
				if len(k) != 8 {
					continue
				}
				var record Download
				if json.Unmarshal(v, &record) != nil {
					continue
				}
				if record.Status != "running" {
					continue
				}
				record.Status = "aborted"
				buf, err := json.Marshal(record)
				if err != nil {
					return err
				}
				if err := bucket.Put(k, buf); err != nil {
					return err
				}
			}
			return nil
		})
	})
}

func withDL(fn func(tx *bolt.Tx) error) error {
	filename, err := dlPath()
	if err != nil {
		return err
	}
	return update(filename, fn)
}

func viewDL(fn func(tx *bolt.Tx) error) error {
	filename, err := dlPath()
	if err != nil {
		return err
	}
	return view(filename, fn)
}
