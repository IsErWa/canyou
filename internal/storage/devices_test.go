package storage

import (
	"os"
	"path/filepath"
	"testing"

	bolt "go.etcd.io/bbolt"

	"Canyou/internal/config"
)

// TestUpdateDeviceNameWritesToStorePath 改名补登必须落在 store 自己的库路径上。
// 曾因误走全局 config.DatabasePath()：聊天管理器用临时库时，改名 upsert 把测试数据
// 漏写进了真实库，设备名单出现测试残留。此处隔离两个路径并双向断言。
func TestUpdateDeviceNameWritesToStorePath(t *testing.T) {
	root := t.TempDir()
	t.Setenv("LOCALAPPDATA", root)
	storePath := filepath.Join(root, "store", "chat.bbolt")
	store, err := Open(storePath)
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	if err := store.UpdateDeviceName("aaaaaaaaaaaaaaaa", "落库设备"); err != nil {
		t.Fatal(err)
	}
	var name string
	if err := view(storePath, func(tx *bolt.Tx) error {
		rec, err := loadDevice(tx, "aaaaaaaaaaaaaaaa")
		if err != nil {
			return err
		}
		name = rec.Name
		return nil
	}); err != nil {
		t.Fatalf("改名补登未写入 store 库: %v", err)
	}
	if name != "落库设备" {
		t.Fatalf("store 库中的设备名错误: %q", name)
	}
	globalPath, err := config.DatabasePath()
	if err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(globalPath); err == nil {
		t.Fatalf("全局配置库不应被改名补登创建: %s", globalPath)
	}
}
