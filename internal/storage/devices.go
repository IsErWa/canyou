package storage

import (
	"encoding/json"
	"errors"
	"time"

	bolt "go.etcd.io/bbolt"

	"Canyou/internal/config"
)

// deviceRec 是设备名单的落库形态，did 为键；主键 id 供聊天标注设备序号，由桶序列分配。
type deviceRec struct {
	ID           int64  `json:"id"`
	Name         string `json:"name"`
	Theme        string `json:"theme"`
	Color        int    `json:"color"`
	AuthorizedAt string `json:"authorized_at"`
}

// loadDevice 解码设备资料；未登记返回 ErrNotFound，调用方决定回退或报错。
func loadDevice(tx *bolt.Tx, did string) (deviceRec, error) {
	raw := tx.Bucket(devBucket).Get([]byte(did))
	if raw == nil {
		return deviceRec{}, ErrNotFound
	}
	var rec deviceRec
	if err := json.Unmarshal(raw, &rec); err != nil {
		return deviceRec{}, err
	}
	return rec, nil
}

// putDevice 编码写入设备资料。
func putDevice(tx *bolt.Tx, did string, rec deviceRec) error {
	buf, err := json.Marshal(&rec)
	if err != nil {
		return err
	}
	return tx.Bucket(devBucket).Put([]byte(did), buf)
}

// deviceDBPath 门禁设备操作统一走聊天库路径，与聊天共享同一 bbolt 单例句柄。
func deviceDBPath() (string, error) { return config.DatabasePath() }

// LoadAllowedDeviceIDs 加载已登记设备，读取失败时保留已读部分。
func LoadAllowedDeviceIDs() ([]string, error) {
	var ids []string
	err := withDeviceDB(func(tx *bolt.Tx) error {
		c := tx.Bucket(devBucket).Cursor()
		for k, _ := c.First(); k != nil; k, _ = c.Next() {
			ids = append(ids, string(k))
		}
		return nil
	})
	return ids, err
}

// withDeviceDB 在聊天库路径上执行设备名单事务；bbolt 单句柄下不再"短连接"，只是指定同一文件。
func withDeviceDB(fn func(tx *bolt.Tx) error) error {
	filename, err := deviceDBPath()
	if err != nil {
		return err
	}
	return update(filename, fn)
}

// RegisterDevice 仅新增未登记的设备，不覆盖已存在的名称、主题、底色或授权时间。
func RegisterDevice(did, name string, color int) error {
	return withDeviceDB(func(tx *bolt.Tx) error {
		if _, err := loadDevice(tx, did); err == nil {
			return nil
		} else if !errors.Is(err, ErrNotFound) {
			return err
		}
		seq, err := tx.Bucket(devBucket).NextSequence()
		if err != nil {
			return err
		}
		return putDevice(tx, did, deviceRec{
			ID:           int64(seq),
			Name:         name,
			Theme:        "system",
			Color:        color,
			AuthorizedAt: time.Now().Format(time.RFC3339),
		})
	})
}

// DeviceInfo 使用共享句柄读取设备资料，由业务层决定缺失或非法值的回退。
func DeviceInfo(did string) (int64, string, string, error) {
	var id int64
	var name, theme string
	err := withDeviceDB(func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, did)
		if err != nil {
			return err
		}
		id, name, theme = rec.ID, rec.Name, rec.Theme
		return nil
	})
	return id, name, theme, err
}

// SetDeviceTheme 只更新既有设备的主题；未登记保持 ErrNotFound 失败语义，不补建设备。
func SetDeviceTheme(did, theme string) error {
	return withDeviceDB(func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, did)
		if err != nil {
			return err
		}
		rec.Theme = theme
		return putDevice(tx, did, rec)
	})
}

// DeviceDetails 是设备名单的完整只读快照，供调用方按需读取全字段。
type DeviceDetails struct {
	ID           int64
	Name         string
	Theme        string
	Color        int
	AuthorizedAt string
}

// GetDeviceDetails 读取设备完整资料；未登记返回 ErrNotFound。
func GetDeviceDetails(did string) (DeviceDetails, error) {
	var details DeviceDetails
	err := withDeviceDB(func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, did)
		if err != nil {
			return err
		}
		details = DeviceDetails{ID: rec.ID, Name: rec.Name, Theme: rec.Theme, Color: rec.Color, AuthorizedAt: rec.AuthorizedAt}
		return nil
	})
	return details, err
}

// DeleteDevice 从名单移除设备；未登记返回 ErrNotFound。名单日常只增不减，当前用于测试与维护。
func DeleteDevice(did string) error {
	return withDeviceDB(func(tx *bolt.Tx) error {
		if _, err := loadDevice(tx, did); err != nil {
			return err
		}
		return tx.Bucket(devBucket).Delete([]byte(did))
	})
}

// deviceRowID 返回设备名单中该设备的主键编号，供聊天标注设备序号；未登记时返回 0
func (s *Store) deviceRowID(did string) int64 {
	var id int64
	_ = view(s.path, func(tx *bolt.Tx) error {
		if rec, err := loadDevice(tx, did); err == nil {
			id = rec.ID
		}
		return nil
	})
	return id
}

// DeviceMeta 一次读取设备的主键编号与预设底色；未登记时返回 (0, -1)
func (s *Store) DeviceMeta(did string) (int64, int) {
	var id int64
	var color int
	_ = view(s.path, func(tx *bolt.Tx) error {
		if rec, err := loadDevice(tx, did); err == nil {
			id, color = rec.ID, rec.Color
		}
		return nil
	})
	return id, color
}

// DeviceName 读取门禁在设备名单登记的权威设备名；未登记时返回空串
func (s *Store) DeviceName(did string) string {
	var name string
	_ = view(s.path, func(tx *bolt.Tx) error {
		if rec, err := loadDevice(tx, did); err == nil {
			name = rec.Name
		}
		return nil
	})
	return name
}

// UpdateDeviceName 改名时同步门禁名单里的权威设备名：命中已有 did 只更新 name、保留原授权时间；
// 若该设备尚未登记（如未走解锁）则补登记一行。
// 注意走 store 自己的库路径：生产上与 config.DatabasePath() 相同，
// 测试里聊天管理器用临时库，改名补登绝不能漏写到真实库
func (s *Store) UpdateDeviceName(did, name string) error {
	return update(s.path, func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, did)
		if errors.Is(err, ErrNotFound) {
			seq, seqErr := tx.Bucket(devBucket).NextSequence()
			if seqErr != nil {
				return seqErr
			}
			return putDevice(tx, did, deviceRec{
				ID:           int64(seq),
				Name:         name,
				Theme:        "system",
				Color:        -1,
				AuthorizedAt: time.Now().Format(time.RFC3339),
			})
		}
		if err != nil {
			return err
		}
		rec.Name = name
		return putDevice(tx, did, rec)
	})
}

// UpdateDeviceColor 手动更新本设备头像底色索引并写回设备名单；
// 采用与改名相同的 upsert：命中已有 did 只更新 color、保留原名称与授权时间，
// 万一该设备尚未登记（如未走门禁解锁）则补登记一行，确保手动选色一定能持久化；
// 同 UpdateDeviceName，走 store 自己的库路径而非全局配置路径
func (s *Store) UpdateDeviceColor(did, name string, color int) error {
	return update(s.path, func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, did)
		if errors.Is(err, ErrNotFound) {
			seq, seqErr := tx.Bucket(devBucket).NextSequence()
			if seqErr != nil {
				return seqErr
			}
			return putDevice(tx, did, deviceRec{
				ID:           int64(seq),
				Name:         name,
				Theme:        "system",
				Color:        color,
				AuthorizedAt: time.Now().Format(time.RFC3339),
			})
		}
		if err != nil {
			return err
		}
		rec.Color = color
		return putDevice(tx, did, rec)
	})
}
